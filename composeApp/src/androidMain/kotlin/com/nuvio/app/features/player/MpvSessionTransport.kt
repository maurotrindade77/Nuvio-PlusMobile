package com.nuvio.app.features.player

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8

private val ebml = "1a45dfa3".decodeHex()
private val mediaBoxes = listOf("ftyp", "styp", "moof", "moov", "mdat").map { it.encodeUtf8() }

// Do not wait for 1 KiB from a slow source that already supplied a binary header.
// Inspect bytes in place, without consuming them. Never trust a URL suffix or
// advertised video MIME type in place of inspecting a potential playlist.
private fun Response.hasBinaryMediaPrefix(): Boolean {
    val charset = body.contentType()?.charset() ?: Charsets.UTF_8
    if (charset != Charsets.UTF_8) return false
    val source = body.source()
    if (!source.request(1)) return false
    return when (source.buffer[0L].toInt()) {
        0x1a -> source.rangeEquals(0L, ebml)
        0x47 -> source.request(4) && (source.buffer[3L].toInt() and 0x30) != 0 // MPEG-TS
        0 -> mediaBoxes.any { source.rangeEquals(4L, it) }
        else -> false
    }
}

// Local tag only. A resume is bound to the resolved URL and must not
// start a second redirect chain or recover credentials lost on the way.
internal object MpvResumeRequest

private fun Response.exactBody(length: Long): Boolean =
    headers("Content-Length").singleOrNull()?.toLongOrNull() == length &&
        body.contentLength() == length && header("Transfer-Encoding") == null &&
        headers("Content-Encoding").all { it.equals("identity", true) }

private fun Response.hasExactRange(offset: Long, total: Long): Boolean =
    headers("Content-Range").singleOrNull()?.equals("bytes $offset-${total - 1}/$total", true) == true

// Only repair a response that identified the entire file before the interruption.
// Never splice live chunks, arbitrary seeks, or a response which ignored Range.
private fun Response.resumableVersion(initial: Request): String? {
    val total = body.contentLength()
    if (total <= 0L || !exactBody(total) || header("Retry-After") != null ||
        initial.header("Range") != request.header("Range") ||
        initial.headers.names().any { it.startsWith("If-", true) }) return null
    when (initial.header("Range")) {
        null -> if (code != 200 || header("Content-Range") != null ||
            !header("Accept-Ranges").equals("bytes", true)) return null
        "bytes=0-" -> if (code != 206 || !hasExactRange(0L, total)) return null
        else -> return null
    }
    return headers("ETag").singleOrNull()?.takeIf { tag ->
        tag.length in 2..512 && tag.first() == '"' && tag.last() == '"' &&
            tag.substring(1, tag.lastIndex).all { it in '!'..'~' && it != '"' }
    }
}

/**
 * One capability per registered resource, including each playlist child. The native client supplies only a byte range.
 * Neither the upstream URL nor its credentials are visible on the listening socket.
 */
internal class MpvSessionTransport(
    private val scope: PlaybackHttpScope,
    private val client: OkHttpClient,
    private val ask: () -> Boolean = { false },
    private val incompatible: () -> Unit = {},
    private val allowed: (HttpUrl) -> Boolean = { remoteMedia(it.toString()) },
) : Closeable {
    private data class Resource(
        val target: HttpUrl, val root: HttpUrl, val fields: Map<String, String>,
        val parentSecure: Boolean, val extension: String, val playbackRoot: Boolean, val rendition: Int? = null,
    )
    @Volatile var unsupportedManifest = false
        private set
    private val resources = mutableMapOf<String, Resource>()
    private val handles = LinkedHashMap<Resource, String>(128, .75f, true)
    private val roots = mutableSetOf<String>()

    @Synchronized private fun capability(item: Resource, root: Boolean = false): String {
        scope.ensureCurrent()
        require(item.target.toString().length <= 8192 && allowed(item.target))
        val path = handles.getOrPut(item) {
            if (resources.size >= 8192) {
                val oldest = handles.entries.first { it.value !in roots }
                resources.remove(oldest.value)
                handles.remove(oldest.key)
            }
            val name = "/" + UUID.randomUUID() + item.extension
            resources[name] = item
            name
        }
        if (root) {
            require(roots.size < 128 || path in roots)
            roots += path
        }
        return "http://127.0.0.1:${server.localPort}$path"
    }
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    // OkHttp's dispatcher stops tracking a synchronous call once execute() returns.
    // Keep it cancellable through the body, including blocked reads after a source change.
    private val upstreamCalls = ConcurrentHashMap<Socket, Call>()
    private val workers = ThreadPoolExecutor(0, 6, 10, TimeUnit.SECONDS, SynchronousQueue())
    private val server = ServerSocket(0, 6, InetAddress.getByName("127.0.0.1"))

    init {
        thread(isDaemon = true, name = "NuvioMediaSession") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                sockets.add(socket)
                try {
                    workers.execute {
                        try {
                            socket.use { serve(it) }
                        } catch (_: Exception) {
                            // A range seek or session close interrupts either end of the stream.
                        } finally {
                            upstreamCalls.remove(socket)
                            sockets.remove(socket)
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    sockets.remove(socket)
                    socket.close()
                }
            }
        }
    }

    fun register(
        url: String, headers: Map<String, String>, origin: HttpUrl? = null, playbackRoot: Boolean = false,
    ): String {
        scope.ensureCurrent()
        val target = url.toHttpUrl()
        val extension = if (requiresManifestReader(url)) ".m3u8" else ""
        return capability(Resource(target, origin ?: target, sanitizePlaybackHeaders(headers),
            origin?.isHttps == true, extension, playbackRoot && extension.isEmpty()), root = true)
    }

    private fun requestFor(item: Resource) = Request.Builder().url(item.target).apply {
        header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
        for ((name, value) in item.fields) {
            if (item.root.sameMediaOrigin(item.target) || isPublicMediaHeader(name)) header(name, value)
        }
        header("Accept-Encoding", "identity")
    }

    private fun rewrite(item: Resource, response: okhttp3.Response, dash: Boolean): ByteArray {
        val base = response.request.url
        val source = response.body.source()
        require(!source.request(1024L * 1024 + 1))
        val text = source.readUtf8().trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        val manifest = ScopedManifest { value, ext, index ->
            val target = requireNotNull(base.resolve(value))
            require(target.username.isEmpty() && target.password.isEmpty())
            capability(item.copy(target = target, extension = ".$ext", playbackRoot = false, rendition = index,
                parentSecure = item.parentSecure || base.isHttps || item.target.isHttps))
        }
        return (if (dash) manifest.dash(text, base, item.rendition) else manifest.hls(text)).toByteArray()
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 5000
        val input = socket.getInputStream().buffered()
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0 || text.length >= 16384) return
            text.append(b.toChar())
        }
        val lines = text.toString().split("\r\n")
        val parts = lines.first().split(' ')
        if (parts.size != 3 || parts[0] !in setOf("GET", "HEAD")) return
        val resource = synchronized(this) { resources[parts[1]] } ?: return
        val request = requestFor(resource).method(parts[0], null)
        val ranges = lines.filter { it.startsWith("Range:", true) }
        if (ranges.isNotEmpty()) {
            val range = ranges.singleOrNull()?.substringAfter(':')?.trim() ?: return
            if (!range.matches(Regex("bytes=[0-9]{1,19}-[0-9]{0,19}"))) return
            request.header("Range", range)
            if (resource.playbackRoot && range == "bytes=0-") {
                request.tag(PlaybackMediaRoot::class.java, PlaybackMediaRoot)
            }
        }
        scope.ensureCurrent()
        val initial = request.build()
        fun execute(target: Request = initial): Response {
            if (resource.parentSecure && !target.url.isHttps)
                scope.authorizeDowngrade(MediaTransportFailure.InsecureResource)
            val call = client.newCall(target)
            upstreamCalls[socket] = call
            scope.ensureCurrent()
            return call.execute()
        }
        val upstream = try {
            execute()
        } catch (failure: MediaTransportException) {
            if (!failure.requiresConsent || !ask()) {
                scope.decline()
                throw failure
            }
            scope.grantOnce()
            scope.ensureCurrent()
            execute()
        }
        upstream.use { response ->
            scope.ensureCurrent()
            // Forward each upstream block immediately. Another 8 KiB buffer on
            // loopback would hold short reads until more data arrived or EOF.
            val output = socket.getOutputStream()
            val body = response.body
            val sendBody = response.isSuccessful && parts[0] == "GET"
            // Inspect the actual response, including unsigned redirects and extensionless URLs.
            val inspect = sendBody && (response.code == 200 || ranges.isEmpty() || ranges.first().contains("bytes=0-"))
            val binary = inspect && response.hasBinaryMediaPrefix()
            if (inspect && !binary) {
                val prefix = response.peekBody(1024).string().trimStart().lowercase()
                val dash = prefix.startsWith("<mpd") || prefix.startsWith("<?xml")
                if (prefix.startsWith("#extm3u") || dash || prefix.startsWith("<") ||
                    prefix.startsWith("[playlist]") || prefix.startsWith("ffconcat") || prefix.startsWith("edl://")) {
                    val data = try {
                        require(dash || prefix.startsWith("#extm3u"))
                        rewrite(resource, response, dash)
                    } catch (_: Exception) {
                        if (scope.isCurrent && synchronized(this) { parts[1] in roots }) {
                            unsupportedManifest = true
                            incompatible()
                        }
                        output.write("HTTP/1.1 415 Unsupported Media Type\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
                        output.flush()
                        return
                    }
                    scope.ensureCurrent()
                    output.write(("HTTP/1.1 200 OK\r\nConnection: close\r\nCache-Control: no-store\r\n" +
                        "Content-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${data.size}\r\n\r\n").toByteArray())
                    output.write(data)
                    output.flush()
                    return
                }
            }
            // Consent may have changed while waiting for the first upstream bytes.
            scope.ensureCurrent()
            val head = buildString {
                append("HTTP/1.1 ${response.code} Media\r\nConnection: close\r\n")
                // Upstream error pages are never relayed. Advertising their
                // original size makes the native reader see a truncated connection.
                if (!response.isSuccessful) append("Content-Length: 0\r\n")
                for (name in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges")) {
                    if (!response.isSuccessful && (name == "Content-Length" || name == "Content-Type")) continue
                    response.header(name)?.let { append("$name: $it\r\n") }
                }
                append("\r\n")
            }
            output.write(head.toByteArray())
            output.flush()
            if (sendBody) {
                val buffer = ByteArray(32768)
                val version = if (resource.playbackRoot && binary && body.source().buffer[0L] != 0x47.toByte()) {
                    response.resumableVersion(initial)
                } else null
                var delivered = 0L
                fun forward(reply: Response) {
                    val source = reply.body.byteStream()
                    while (scope.isCurrent) {
                        // A player-side disconnect or seek (output.write failure)
                        // must never open another upstream connection.
                        val count = try {
                            source.read(buffer)
                        } catch (failure: IOException) {
                            if (version == null || reply !== response || failure is javax.net.ssl.SSLException ||
                                Thread.currentThread().isInterrupted) throw failure
                            return
                        }
                        if (count < 0 || !scope.isCurrent) return
                        output.write(buffer, 0, count)
                        delivered += count
                    }
                }
                forward(response)
                val total = body.contentLength()
                if (version != null && delivered in 1L until total && scope.isCurrent && !socket.isClosed) {
                    response.close()
                    val resume = response.request.newBuilder()
                        .header("Range", "bytes=$delivered-")
                        .header("If-Range", version)
                        .tag(MpvResumeRequest::class.java, MpvResumeRequest)
                        .build()
                    execute(resume).use { next ->
                        scope.ensureCurrent()
                        if (next.request.url == resume.url && next.code == 206 &&
                            next.headers("ETag").singleOrNull() == version && next.hasExactRange(delivered, total) &&
                            next.exactBody(total - delivered)
                        ) forward(next)
                    }
                }
                output.flush()
            }
        }
    }

    override fun close() {
        server.close()
        scope.close()
        upstreamCalls.values.forEach { it.cancel() }
        workers.shutdownNow()
        sockets.forEach { runCatching { it.close() } }
        synchronized(this) { resources.clear(); handles.clear(); roots.clear() }
    }
}
