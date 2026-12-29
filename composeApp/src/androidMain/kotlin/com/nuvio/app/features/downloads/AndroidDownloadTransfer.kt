package com.nuvio.app.features.downloads

import com.nuvio.app.core.network.withAppDns
import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import com.nuvio.app.features.player.sameMediaOrigin
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import okhttp3.Call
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

// The media player has its own session policy. A background download may
// switch to cleartext only with a decision for this specific transfer.
private fun DownloadItem.checkRedirectAccess() {
    if (!httpConsent || PlaybackHttpPolicy.state.value.mode == PlaybackHttpMode.Block) {
        throw DownloadRedirectException(DownloadRedirectException.Reason.Insecure)
    }
}

private val controlledHeaders = setOf(
    "host", "content-length", "connection", "transfer-encoding", "proxy-authorization",
    "range", "if-range", "accept-encoding",
)
private const val MAX_REDIRECTS = 8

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

internal class DownloadHttpException(val statusCode: Int) : IOException("Download failed: HTTP $statusCode")

internal suspend fun transferAndroidDownload(
    item: DownloadItem,
    directory: File,
    validator: String?,
    client: OkHttpClient = downloadHttpClient,
    checkAccess: () -> Unit = {},
    quickReconnect: Boolean = false,
    onReconnect: (Long, Long?) -> Unit = { _, _ -> },
    onHeaders: (totalBytes: Long?, validator: String?) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): File = coroutineScope {
    val activeCall = AtomicReference<Call?>()
    val transfer = async(Dispatchers.IO) {
        try {
            require(File(item.fileName).name == item.fileName && item.fileName.isNotBlank())
            check(directory.isDirectory || directory.mkdirs()) { "Cannot create downloads directory" }
            val partial = File(directory, "${item.fileName}.part")
            var offset = partial.takeIf(File::isFile)?.length() ?: 0L
            var restarted = false
            var reconnectAvailable = quickReconnect
            var resumeToken = validator
            var expectedTotal = item.totalBytes
            var target = item.sourceUrl.toHttpUrl()
            val visited = mutableSetOf<HttpUrl>()
            var includePrivateHeaders = true
            var downgraded = false
            fun requireSpace(remaining: Long?) {
                val free = directory.usableSpace
                if (free < 32L * 1024 * 1024 || (remaining ?: 0L) > free - 32L * 1024 * 1024) {
                    throw InsufficientStorage()
                }
            }

            while (true) {
                ensureActive()
                checkAccess()
                requireSpace(null)
                val key = target.newBuilder().fragment(null).build()
                if (!visited.add(key) || visited.size > MAX_REDIRECTS + 1) {
                    throw DownloadRedirectException(DownloadRedirectException.Reason.LoopOrLimit)
                }
                if (downgraded && !target.isHttps) item.checkRedirectAccess()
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
                val call = client.newCall(request)
                activeCall.set(call)
                ensureActive()
                call.execute().use { response ->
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
                    if (response.code == 416 && offset > 0L && !restarted) {
                        // Retry this final URL without a range, without re-requesting the resolver.
                        visited.remove(key)
                        offset = 0L
                        restarted = true
                        return@use
                    }
                    if (!response.isSuccessful) throw DownloadHttpException(response.code)
                    val type = response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                    if ((response.code != 200 && response.code != 206) ||
                        type.startsWith("text/") || type.contains("json") || type.contains("mpegurl") ||
                        type.contains("dash+xml") || type == "application/xml"
                    ) throw InvalidOfflineVideo()
                    val range = response.header("Content-Range")?.let(::parseDownloadContentRange)
                    val resumed = response.code == 206
                    if (resumed && (range == null || range.first != offset)) {
                        throw IOException("Server returned an invalid download range")
                    }
                    val startingBytes = if (resumed) offset else 0L
                    val body = response.body
                    val contentLength = body.contentLength().takeIf { it >= 0L }
                    if (contentLength == 0L) throw InvalidOfflineVideo()
                    val totalBytes = if (resumed) range?.total else contentLength
                    if (resumed && (totalBytes == null || range == null ||
                            range.last != totalBytes - 1L ||
                            (contentLength != null && contentLength != totalBytes - startingBytes))) {
                        throw InvalidOfflineVideo()
                    }
                    val responseValidator = response.resumeValidator()
                    if (resumed && offset > 0L) {
                        if (resumeToken == null || responseValidator == null) {
                            // A matching byte range cannot establish that the prefix is still valid.
                            // Keep the old prefix until we have a usable full response.
                            visited.remove(key)
                            offset = 0L
                            restarted = true
                            return@use
                        }
                        if (responseValidator != resumeToken ||
                            (expectedTotal != null && expectedTotal != totalBytes)
                        ) throw InvalidOfflineVideo()
                    }
                    if (startingBytes == 0L && partial.length() > 0L) {
                        // The old prefix cannot be used when starting at byte zero.
                        // Truncate it before storing a validator for the new representation.
                        FileOutputStream(partial, false).use { it.fd.sync() }
                    }
                    requireSpace(totalBytes?.minus(startingBytes))
                    onHeaders(totalBytes, responseValidator)
                    var downloaded = startingBytes
                    onProgress(downloaded, totalBytes)
                    var readError: IOException? = null
                    val input = body.byteStream()
                    FileOutputStream(partial, startingBytes > 0L).use { file ->
                        file.buffered(128 * 1024).use { output ->
                            val buffer = ByteArray(64 * 1024)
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
                                    checkAccess()
                                    if (downgraded && !target.isHttps) item.checkRedirectAccess()
                                    requireSpace(totalBytes?.minus(downloaded))
                                    nextCheck = downloaded + 4L * 1024 * 1024
                                }
                                output.write(buffer, 0, size)
                                if (downloaded == startingBytes) output.flush()
                                downloaded += size
                                onProgress(downloaded, totalBytes)
                            }
                            output.flush()
                            file.fd.sync()
                        }
                    }
                    ensureActive()
                    if (totalBytes != null && downloaded > totalBytes) throw InvalidOfflineVideo()
                    if (readError != null || (totalBytes != null && downloaded < totalBytes)) {
                        // Only retry an interrupted body, once, at the already resolved URL.
                        // Never replay a denial, a disk error, or private headers lost on redirect.
                        if (!reconnectAvailable) {
                            throw readError ?: IOException("Download ended before all bytes were received")
                        }
                        reconnectAvailable = false
                        resumeToken = responseValidator
                        expectedTotal = totalBytes
                        offset = if (responseValidator != null) downloaded else 0L
                        visited.remove(key)
                        onReconnect(downloaded, totalBytes)
                        return@use
                    }
                    if (downloaded == 0L) throw InvalidOfflineVideo()
                    return@async partial
                }
            }
            @Suppress("UNREACHABLE_CODE")
            partial
        } catch (error: Exception) {
            // Closing a cancelled HTTP call throws IOException from its blocking read.
            ensureActive()
            throw error
        }
    }
    try {
        transfer.await()
    } finally {
        activeCall.get()?.cancel()
    }
}

internal data class DownloadRange(val first: Long, val last: Long, val total: Long?)

internal fun parseDownloadContentRange(value: String): DownloadRange? {
    val match = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)").matchEntire(value.trim()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull()
    if (end < start || (total != null && end >= total)) return null
    return DownloadRange(start, end, total)
}
