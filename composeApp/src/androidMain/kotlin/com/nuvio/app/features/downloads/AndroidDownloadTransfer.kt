package com.nuvio.app.features.downloads

import com.nuvio.app.core.network.withAppDns
import kotlinx.coroutines.delay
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
import okhttp3.OkHttpClient
import okhttp3.Request

internal val downloadHttpClient = OkHttpClient.Builder().withAppDns()
    .connectTimeout(60, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    .followRedirects(true)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .addNetworkInterceptor { chain ->
        // OkHttp retains custom source headers across redirects. Never forward
        // private tokens, cookies or a signed Referer to another origin.
        val initial = chain.call().request().url
        val request = chain.request()
        val target = request.url
        val safe = if (initial.host == target.host && initial.port == target.port && initial.scheme == target.scheme) {
            request
        } else request.newBuilder().apply {
            for (key in request.headers.names()) {
                if (key.lowercase() !in setOf("host", "connection", "accept", "accept-encoding", "range", "if-range")) {
                    removeHeader(key)
                }
            }
        }.build()
        chain.proceed(safe)
    }
    .build()

internal class DownloadHttpException(val statusCode: Int) : IOException("Download failed: HTTP $statusCode")

internal suspend fun transferAndroidDownload(
    item: DownloadItem,
    directory: File,
    validator: String?,
    client: OkHttpClient = downloadHttpClient,
    checkAccess: () -> Unit = {},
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
                val request = Request.Builder().url(item.sourceUrl).apply {
                    item.sourceHeaders.forEach { (key, value) ->
                        if (!key.equals("Range", true) && !key.equals("If-Range", true) &&
                            !key.equals("Accept-Encoding", true)) header(key, value)
                    }
                    header("Accept-Encoding", "identity")
                    if (offset > 0L) {
                        header("Range", "bytes=$offset-")
                        validator?.let { header("If-Range", it) }
                    }
                }.build()
                val call = client.newCall(request)
                activeCall.set(call)
                ensureActive()
                call.execute().use { response ->
                    if (response.code == 416 && offset > 0L && !restarted) {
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
                    val responseValidator = response.header("ETag")?.takeUnless { it.startsWith("W/") }
                        ?: response.header("Last-Modified")
                    if (resumed && offset > 0L && validator != null && responseValidator != null &&
                        responseValidator != validator) throw InvalidOfflineVideo()
                    if (!resumed && partial.length() > 0L) {
                        // The old prefix cannot be used after a full 200 response.
                        // Truncate it before storing a validator for the new representation.
                        FileOutputStream(partial, false).use { it.fd.sync() }
                    }
                    requireSpace(totalBytes?.minus(startingBytes))
                    onHeaders(totalBytes, responseValidator ?: validator.takeIf { resumed })
                    var downloaded = startingBytes
                    onProgress(downloaded, totalBytes)
                    body.byteStream().use { input ->
                        FileOutputStream(partial, resumed && offset > 0L).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var nextCheck = startingBytes
                            var playbackBytes = 0
                            while (true) {
                                ensureActive()
                                val size = input.read(buffer)
                                if (size == -1) break
                                if (downloaded >= nextCheck) {
                                    checkAccess()
                                    requireSpace(totalBytes?.minus(downloaded))
                                    nextCheck = downloaded + 4L * 1024 * 1024
                                }
                                // Leave bandwidth and disk time for foreground playback.
                                if (PlaybackPriority.inUse) {
                                    playbackBytes += size
                                    if (playbackBytes >= buffer.size) {
                                        playbackBytes -= buffer.size
                                        delay(65L)
                                    }
                                }
                                output.write(buffer, 0, size)
                                downloaded += size
                                onProgress(downloaded, totalBytes)
                            }
                            output.fd.sync()
                        }
                    }
                    ensureActive()
                    if (downloaded == 0L) throw InvalidOfflineVideo()
                    if (totalBytes != null && downloaded != totalBytes) {
                        throw IOException("Download ended before all bytes were received")
                    }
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
