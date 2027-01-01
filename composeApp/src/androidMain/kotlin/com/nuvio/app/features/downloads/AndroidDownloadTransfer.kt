package com.nuvio.app.features.downloads

import androidx.media3.common.MimeTypes
import com.nuvio.app.core.network.withAppDns
import com.nuvio.app.features.downloads.InvalidDownloadRange.Reason
import com.nuvio.app.features.player.mimeTypeFromHeader
import com.nuvio.app.features.player.sameMediaOrigin
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Protocol
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal val downloadHttpClient = OkHttpClient.Builder().withAppDns()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .build()

internal class DownloadRedirectException(val reason: Reason) : IOException(reason.name) {
    enum class Reason { Invalid, LoopOrLimit, Insecure }
}

// Read the current policy again before connecting and while transferring.
// AlwaysAllow is a preference, never copy it into per-item consent.
private fun DownloadItem.checkRedirectAccess() {
    if (!allowsHttpMedia()) {
        throw DownloadRedirectException(DownloadRedirectException.Reason.Insecure)
    }
}

private val controlledHeaders = setOf(
    "host", "content-length", "connection", "transfer-encoding", "proxy-authorization",
    "range", "if-range", "accept-encoding",
)
private const val MAX_REDIRECTS = 8
// Limit amplification by endpoints returning tiny ranges to an open-ended GET.
private const val MIN_NONFINAL_BYTES = 64L * 1024
private const val MAX_SEGMENTS = 4096
private const val ACCESS_CHECK_BYTES = 4L * 1024 * 1024

// HTTP/1 may close a keep-alive connection between two slices. OkHttp
// reports EOF reading the response status as a wrapped IOException. Do not
// include timeouts, TLS errors, connect failures, or protocol rejections.
private fun IOException.closedBetweenSlices(): Boolean =
    this is EOFException || (javaClass == IOException::class.java && cause is EOFException) ||
        javaClass == SocketException::class.java

private fun Response.requiresFreshConnection(): Boolean {
    // Connection can be repeated or comma-separated. A close token anywhere wins,
    // including when a proxy has appended its own options after "close".
    if (protocol != Protocol.HTTP_1_0 && protocol != Protocol.HTTP_1_1) return false
    var persistent = protocol == Protocol.HTTP_1_1
    // A standalone close in the last field already makes OkHttp discard the socket.
    if (persistent && header("Connection").equals("close", ignoreCase = true)) return false
    for (field in headers("Connection")) {
        for (option in field.split(',')) {
            when (option.trim().lowercase()) {
                "close" -> return true
                "keep-alive" -> persistent = true
            }
        }
    }
    return !persistent
}

// If a server ignores Range but confirms the same version, verify the overlap
// before appending. Only a network read failure can use the quick reconnect.
private inline fun verifySavedPrefix(
    partial: File, size: Long, input: InputStream, onVerified: (Long) -> Unit,
): IOException? {
    val received = ByteArray(8 * 1024)
    val saved = ByteArray(received.size)
    DataInputStream(partial.inputStream().buffered(received.size)).use { disk ->
        var remaining = size
        while (remaining > 0L) {
            val count = try {
                input.read(received, 0, minOf(remaining, received.size.toLong()).toInt())
            } catch (failure: IOException) {
                return failure
            }
            if (count <= 0) return EOFException()
            disk.readFully(saved, 0, count)
            // OkHttp usually returns 8 KiB. Compare only new bytes on fragmented reads.
            val matches = if (count == received.size) received.contentEquals(saved)
                else (0 until count).all { received[it] == saved[it] }
            if (!matches) throw InvalidDownloadRange(Reason.Changed)
            remaining -= count
            onVerified(size - remaining)
        }
    }
    return null
}

// RFC 9110 §8.8.2.2: a last-modified date alone is not a strong validator.
private fun Response.resumeValidator(): String? {
    val tag = headers("ETag").singleOrNull()
    if (tag != null && tag.length >= 2 && tag.first() == '"' && tag.last() == '"' &&
        tag.substring(1, tag.lastIndex).none { it == '"' || it <= ' ' || it.code == 127 }
    ) return tag
    if (headers("ETag").isNotEmpty()) return null
    val modified = headers.getDate("Last-Modified") ?: return null
    val date = headers.getDate("Date") ?: return null
    return headers("Last-Modified").singleOrNull()?.takeIf { date.time - modified.time >= 60_000L }
}

private val unsatisfiedRange = Regex("""bytes[ \t]+\*/([0-9]+)""", RegexOption.IGNORE_CASE)

// A job may be stopped after the last write, before the local file is finalized.
// A 416 alone does not establish EOF. Require the server to corroborate both the
// exact representation and the total measured on the original response.
private fun Response.confirmsSavedEnd(offset: Long, total: Long?, token: String?): Boolean {
    if (code != 416 || offset != total || token?.startsWith('"') != true || resumeValidator() != token) {
        return false
    }
    val field = headers("Content-Range").singleOrNull() ?: return false
    return unsatisfiedRange.matchEntire(field.trim())?.groupValues?.get(1)?.toLongOrNull() == offset
}

private fun Response.checkMediaType() {
    val type = header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
    if (type.contains("mpegurl") || type.contains("dash+xml")) throw InvalidDownloadRange(Reason.Playlist)
    if (type == "text/plain" && code == 200 && headers("Content-Type").size == 1 &&
        header("WWW-Authenticate") == null && header("Proxy-Authenticate") == null
    ) {
        // Some hosts label a binary file as plain text. Peek only at the start of
        // a full body, never an arbitrary range. Media3 still validates the saved sample.
        val prefix = peekBody(12L).bytes()
        when (mimeTypeFromHeader(prefix)) {
            MimeTypes.VIDEO_MATROSKA -> return
            MimeTypes.VIDEO_MP4 -> if (prefix[0] == 0.toByte()) return
        }
    }
    if (type.startsWith("text/") || type.contains("json") || type == "application/xml") {
        throw InvalidDownloadRange(Reason.NonVideo)
    }
}

internal class DownloadHttpException(val statusCode: Int) : IOException("Download failed: HTTP $statusCode")

// Keep the durable representation and the request that opened its replacement
// separate from the transient validator and offset of individual HTTP 206 slices.
private data class PendingReplacement(
    val file: File,
    val requestOffset: Long,
    val originalValidator: String?,
    val originalTotal: Long?,
)

internal suspend fun transferAndroidDownload(
    item: DownloadItem,
    directory: File,
    validator: String?,
    client: OkHttpClient = downloadHttpClient,
    checkAccess: () -> Unit = {},
    quickReconnect: Boolean = false,
    onReconnect: (Long, Long?) -> Unit = { _, _ -> },
    onPreviewProgress: (Long, Long?) -> Unit = { _, _ -> },
    onHeaders: (totalBytes: Long?, validator: String?) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): File = coroutineScope {
    val activeCall = AtomicReference<Call?>()
    val transfer = async(Dispatchers.IO) {
        var replacement: PendingReplacement? = null
        var retryingFull = false
        try {
            require(File(item.fileName).name == item.fileName && item.fileName.isNotBlank())
            check(directory.isDirectory || directory.mkdirs()) { "Cannot create downloads directory" }
            val partial = File(directory, "${item.fileName}.part")
            // With no stored validator a 206 would only force another full GET.
            var offset = if (validator != null) partial.length() else 0L
            var restarted = false
            var segments = 0
            val staging = File(directory, "${item.fileName}.part.new")
            // An interrupted full response is never a candidate for range resumption.
            if (staging.exists() && !staging.delete()) throw IOException("Cannot clear temporary file")
            var reconnectAvailable = quickReconnect
            var continuingSlice = false
            var forceFresh = false
            var resumeToken = validator
            var expectedTotal = item.totalBytes
            var target = item.sourceUrl.toHttpUrl()
            val visited = mutableSetOf<HttpUrl>()
            // Reusing a closing socket before its FIN arrives loses the next
            // conditional GET. Isolate only such origins, without replaying requests.
            val nonPersistent = mutableSetOf<HttpUrl>()
            val freshClient by lazy {
                client.newBuilder().connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)).build()
            }
            var includePrivateHeaders = true
            var downgraded = false
            fun checkTargetAccess() {
                checkAccess()
                if (downgraded && !target.isHttps) item.checkRedirectAccess()
            }
            fun requireSpace(remaining: Long?) {
                val free = directory.usableSpace
                if (free < 32L * 1024 * 1024 || (remaining ?: 0L) > free - 32L * 1024 * 1024) {
                    throw InsufficientStorage()
                }
            }

            // A bounded-range server can return thousands of slices for one video.
            // Reuse the transport buffer for all of them, including a reconnect.
            val buffer = ByteArray(64 * 1024)
            while (true) {
                ensureActive()
                checkTargetAccess()
                requireSpace(null)
                val key = target.newBuilder().fragment(null).build()
                if (!visited.add(key) || visited.size > MAX_REDIRECTS + 1) {
                    throw DownloadRedirectException(DownloadRedirectException.Reason.LoopOrLimit)
                }
                val request = Request.Builder().url(target).apply {
                    // Even Accept may have source-specific parameters. Only carry transport headers.
                    if (includePrivateHeaders) item.sourceHeaders.forEach { (name, value) ->
                        if (name.lowercase() !in controlledHeaders) header(name, value)
                    }
                    header("Accept-Encoding", "identity")
                    if (offset > 0L) {
                        header("Range", "bytes=$offset-")
                        resumeToken?.let { header("If-Range", it) }
                    }
                }.build()
                val transport = if (forceFresh || nonPersistent.any { it.sameMediaOrigin(target) }) freshClient else client
                forceFresh = false
                val call = transport.newCall(request)
                activeCall.set(call)
                ensureActive()
                val reply = try {
                    call.execute()
                } catch (error: IOException) {
                    ensureActive()
                    // Only the immediate continuation of an accepted slice may
                    // be replayed. A resolver or redirect never earns a retry.
                    if (!continuingSlice || !reconnectAvailable || call.isCanceled() ||
                        !error.closedBetweenSlices()) throw error
                    reconnectAvailable = false
                    forceFresh = true
                    visited.remove(key)
                    // Keep the same Range and If-Range, including for a staged
                    // replacement. Report only the original on-disk progress.
                    val pending = replacement
                    onReconnect(partial.length(), if (pending == null) expectedTotal else pending.originalTotal)
                    continue
                }
                continuingSlice = false
                reply.use { response ->
                    if (response.requiresFreshConnection()) nonPersistent.add(key)
                    if (response.isRedirect) {
                        val next = response.headers("Location").singleOrNull()?.trim()
                            ?.takeIf { it.isNotEmpty() }?.let(target::resolve)
                        if (next == null || next.username.isNotEmpty() || next.password.isNotEmpty()) {
                            throw DownloadRedirectException(DownloadRedirectException.Reason.Invalid)
                        }
                        // Once we leave the origin never restore private headers in this chain.
                        includePrivateHeaders = includePrivateHeaders && target.sameMediaOrigin(next)
                        if (target.isHttps && !next.isHttps) downgraded = true
                        target = next
                        return@use
                    }
                    // Some sources serve the whole file but reject a conditional range.
                    // Never retry a plain 406 or a response specifying a server wait.
                    if (offset > 0L && !restarted && (response.code == 406 || response.code == 416) &&
                        response.header("Retry-After") == null && response.header("WWW-Authenticate") == null &&
                        response.header("Proxy-Authenticate") == null
                    ) {
                        if (response.confirmsSavedEnd(offset, expectedTotal, resumeToken) &&
                            partial.length() == offset && hasOfflineVideo(partial)
                        ) {
                            ensureActive()
                            checkTargetAccess()
                            return@async partial
                        }
                        retryingFull = response.code == 406
                        if (retryingFull) reconnectAvailable = false
                        visited.remove(key)
                        offset = 0L
                        restarted = true
                        return@use
                    }
                    if (!response.isSuccessful) throw DownloadHttpException(response.code)
                    if (response.code == 204 || response.code == 205) throw InvalidDownloadRange(Reason.Empty)
                    if (response.code != 200 && response.code != 206) throw InvalidDownloadRange()
                    val range = response.headers("Content-Range").singleOrNull()?.let(::parseDownloadContentRange)
                    val resumed = response.code == 206
                    if (response.headers("Content-Encoding").any { !it.equals("identity", true) }) {
                        throw InvalidDownloadRange(Reason.Encoding)
                    }
                    if ((!resumed && response.header("Content-Range") != null) ||
                        (resumed && (retryingFull || range == null || range.first != offset))
                    ) throw InvalidDownloadRange()
                    val body = response.body
                    val contentLength = body.contentLength().takeIf { it >= 0L }
                    if (contentLength == 0L) throw InvalidDownloadRange(Reason.Empty)
                    response.checkMediaType()
                    val responseValidator = response.resumeValidator()
                    val sameVersion = resumeToken != null && resumeToken == responseValidator
                    val verifyOverlap = !resumed && sameVersion && !retryingFull && offset > 0L
                    val startingBytes = if (resumed || verifyOverlap) offset else 0L
                    // A wildcard in a 206 is legal. Reuse a measured total only for
                    // a resumed request confirmed by the same strong entity tag.
                    val totalBytes = if (resumed) {
                        range?.total ?: expectedTotal.takeIf {
                            offset > 0L && sameVersion && responseValidator?.startsWith('"') == true
                        }
                    } else contentLength ?: expectedTotal.takeIf { verifyOverlap }
                    if (totalBytes != null && startingBytes > totalBytes) throw InvalidDownloadRange()
                    // The server may supply less than the entire remaining representation.
                    // Validate both the advertised slice and its actual bytes before advancing.
                    val endExclusive = if (resumed) {
                        segments++
                        if (range == null || totalBytes == null || range.last >= totalBytes) {
                            throw InvalidDownloadRange()
                        }
                        val length = range.last - range.first + 1L
                        if (contentLength != null && contentLength != length) throw InvalidDownloadRange()
                        if (range.last + 1L < totalBytes && (responseValidator == null || length < MIN_NONFINAL_BYTES)) {
                            throw InvalidDownloadRange()
                        }
                        range.last + 1L
                    } else totalBytes
                    if (resumed && offset > 0L) {
                        if (resumeToken == null || responseValidator == null) {
                            // A matching byte range cannot establish that the prefix is still valid.
                            // A second unverified final slice would otherwise restart
                            // the same multi-segment sequence up to MAX_SEGMENTS.
                            if (restarted) throw InvalidDownloadRange()
                            visited.remove(key)
                            offset = 0L
                            restarted = true
                            return@use
                        }
                        if (responseValidator != resumeToken) throw InvalidDownloadRange(Reason.Changed)
                    }
                    // Reject a length conflict before truncating a known representation.
                    if (sameVersion && expectedTotal != null && totalBytes != null && totalBytes != expectedTotal) {
                        throw InvalidDownloadRange(Reason.Changed)
                    }
                    // A restart from zero can also arrive as a sequence of 206s.
                    // Stage that entire sequence, including any subsequent full
                    // response, before replacing a resumable file.
                    val startsOver = !verifyOverlap && (!resumed || offset == 0L)
                    if (replacement == null && (retryingFull ||
                            (startsOver && resumeToken != null && partial.length() > 0L))) {
                        replacement = PendingReplacement(staging, offset, resumeToken, expectedTotal)
                    }
                    val pending = replacement
                    val outputFile = pending?.file ?: partial
                    val reclaimable = if (startingBytes == 0L) outputFile.length() else 0L
                    requireSpace(totalBytes?.minus(startingBytes)?.minus(reclaimable))
                    if (reclaimable > 0L) {
                        // The old prefix cannot be used when starting at byte zero.
                        // Truncate it before storing a validator for the new representation.
                        FileOutputStream(outputFile, false).use { it.fd.sync() }
                    }
                    // Until a replacement is complete the original prefix and its validator
                    // must remain usable after a crash, pause or another failed response.
                    if (pending == null && (!resumed || segments == 1 || responseValidator != resumeToken ||
                            totalBytes != expectedTotal)) onHeaders(totalBytes, responseValidator)
                    var downloaded = startingBytes
                    val input = body.byteStream()
                    var readError = if (verifyOverlap) {
                        checkTargetAccess()
                        var nextCheck = ACCESS_CHECK_BYTES
                        verifySavedPrefix(outputFile, startingBytes, input) { verified ->
                            ensureActive()
                            if (verified >= nextCheck) {
                                checkTargetAccess()
                                nextCheck = verified + ACCESS_CHECK_BYTES
                            }
                            onPreviewProgress(verified, totalBytes)
                        }
                    } else null
                    val report = if (pending != null) onPreviewProgress else onProgress
                    if (readError == null) FileOutputStream(outputFile, startingBytes > 0L).use { file ->
                        file.buffered(128 * 1024).use { output ->
                            var nextCheck = startingBytes
                            while (true) {
                                ensureActive()
                                val size = try {
                                    input.read(buffer)
                                } catch (error: IOException) {
                                    ensureActive()
                                    readError = error
                                    break
                                }
                                if (size == -1) break
                                if (downloaded >= nextCheck) {
                                    checkTargetAccess()
                                    requireSpace(totalBytes?.minus(downloaded))
                                    nextCheck = downloaded + ACCESS_CHECK_BYTES
                                }
                                if (endExclusive != null && size > endExclusive - downloaded) {
                                    if (startingBytes == 0L) throw InvalidOfflineVideo()
                                    // A chunked reply can outgrow the promised interval after
                                    // several writes. Roll back this response only. Throwing a
                                    // generic invalid-video error would erase the prior prefix.
                                    output.flush()
                                    file.channel.truncate(startingBytes)
                                    file.fd.sync()
                                    throw InvalidDownloadRange()
                                }
                                output.write(buffer, 0, size)
                                if (downloaded == startingBytes) output.flush()
                                downloaded += size
                                report(downloaded, totalBytes)
                            }
                            output.flush()
                            if (downloaded != endExclusive || endExclusive == totalBytes) file.fd.sync()
                        }
                    }
                    ensureActive()
                    if (readError != null || (endExclusive != null && downloaded < endExclusive)) {
                        // Only retry an interrupted body, once, at the already resolved URL.
                        // Never replay a denial, a disk error, or private headers lost on redirect.
                        if (!reconnectAvailable) {
                            throw readError ?: EOFException("Download ended before all bytes were received")
                        }
                        reconnectAvailable = false
                        visited.remove(key)
                        if (pending != null) {
                            // The preview has no durable bytes. Retry using only the
                            // original request state, never the incomplete replacement.
                            if (!pending.file.delete()) throw IOException("Cannot clear temporary file")
                            replacement = null
                            offset = pending.requestOffset
                            resumeToken = pending.originalValidator
                            expectedTotal = pending.originalTotal
                            onReconnect(partial.length(), expectedTotal)
                        } else {
                            resumeToken = responseValidator
                            expectedTotal = totalBytes
                            offset = if (responseValidator != null) downloaded else 0L
                            onReconnect(downloaded, totalBytes)
                        }
                        return@use
                    }
                    if (downloaded == 0L) throw InvalidOfflineVideo()
                    if (totalBytes != null && downloaded < totalBytes) {
                        // Yield to the existing bounded OS retry without discarding valid slices.
                        if (segments >= MAX_SEGMENTS) throw IOException("Range request budget reached")
                        offset = downloaded
                        continuingSlice = responseValidator?.startsWith('"') == true
                        resumeToken = responseValidator
                        expectedTotal = totalBytes
                        visited.remove(key)
                        return@use
                    }
                    if (pending != null) {
                        checkTargetAccess()
                        if (sameVersion && expectedTotal != null && downloaded != expectedTotal) throw InvalidOfflineVideo()
                        if (!hasOfflineVideo(outputFile)) throw InvalidOfflineVideo()
                        ensureActive()
                        checkTargetAccess()
                        // Clear the old validator before the atomic swap, never pair it with new bytes.
                        onHeaders(pending.originalTotal, null)
                        if (!outputFile.renameTo(partial)) {
                            onHeaders(pending.originalTotal, pending.originalValidator)
                            throw IOException("Cannot install replacement")
                        }
                        onHeaders(downloaded, responseValidator)
                    }
                    return@async partial
                }
            }
            @Suppress("UNREACHABLE_CODE")
            partial
        } catch (error: Exception) {
            // Closing a cancelled HTTP call throws IOException from its blocking read.
            ensureActive()
            // A rejected replacement says nothing about the existing prefix.
            if (retryingFull && error is InvalidOfflineVideo) throw DownloadHttpException(406)
            if (replacement != null && error is InvalidOfflineVideo && error !is InvalidDownloadRange) {
                throw InvalidDownloadRange(Reason.NonVideo)
            }
            throw error
        } finally {
            replacement?.file?.delete()
        }
    }
    try {
        transfer.await()
    } finally {
        activeCall.get()?.cancel()
    }
}

internal data class DownloadRange(val first: Long, val last: Long, val total: Long?)

private val downloadContentRange = Regex("""bytes[ \t]+([0-9]+)-([0-9]+)/([0-9]+|\*)""", RegexOption.IGNORE_CASE)

internal fun parseDownloadContentRange(value: String): DownloadRange? {
    val match = downloadContentRange.matchEntire(value.trim()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = if (match.groupValues[3] == "*") null else match.groupValues[3].toLongOrNull() ?: return null
    if (end < start || (total != null && end >= total)) return null
    return DownloadRange(start, end, total)
}
