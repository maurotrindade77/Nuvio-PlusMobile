package com.nuvio.app.features.player

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * One capability per progressive resource. The native client supplies only a byte range.
 * Neither the upstream URL nor its credentials are visible on the listening socket.
 */
internal class MpvSessionTransport(
    private val scope: PlaybackHttpScope,
    private val client: OkHttpClient,
    private val ask: () -> Boolean = { false },
    private val allowed: (HttpUrl) -> Boolean = { remoteMedia(it.toString()) },
) : Closeable {
    private val resources = ConcurrentHashMap<String, Request>()
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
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

    fun register(url: String, headers: Map<String, String>, origin: HttpUrl? = null): String {
        scope.ensureCurrent()
        val target = url.toHttpUrl()
        require(allowed(target) && resources.size < 128)
        val request = Request.Builder().url(target).apply {
            origin?.let { tag(HttpUrl::class.java, it) }
            header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
            for ((name, value) in sanitizePlaybackHeaders(headers)) {
                if (origin == null || origin.sameMediaOrigin(target) || isPublicMediaHeader(name)) header(name, value)
            }
            header("Accept-Encoding", "identity")
        }.build()
        val path = "/" + UUID.randomUUID()
        resources[path] = request
        return "http://127.0.0.1:${server.localPort}$path"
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
        val resource = resources[parts[1]] ?: return
        val request = resource.newBuilder().method(parts[0], null)
        val ranges = lines.filter { it.startsWith("Range:", true) }
        if (ranges.isNotEmpty()) {
            val range = ranges.singleOrNull()?.substringAfter(':')?.trim() ?: return
            if (!range.matches(Regex("bytes=[0-9]{1,19}-[0-9]{0,19}"))) return
            request.header("Range", range)
        }
        scope.ensureCurrent()
        fun execute(): okhttp3.Response {
            if (resource.tag(HttpUrl::class.java)?.isHttps == true && !resource.url.isHttps)
                scope.authorizeDowngrade(MediaTransportFailure.InsecureResource)
            return client.newCall(request.build()).execute()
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
            val output = socket.getOutputStream().buffered()
            val body = response.body
            val sendBody = response.isSuccessful && parts[0] == "GET"
            // A mislabeled adaptive playlist must never escape the scoped HTTP client.
            if (sendBody && (ranges.isEmpty() || ranges.first().contains("bytes=0-"))) {
                val prefix = response.peekBody(512).string().trimStart().lowercase()
                if (prefix.startsWith("#ext") || prefix.startsWith("<") || prefix.startsWith("[playlist]") ||
                    prefix.startsWith("ffconcat") || prefix.startsWith("edl://")) return
            }
            val head = buildString {
                append("HTTP/1.1 ${response.code} Media\r\nConnection: close\r\n")
                for (name in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges")) {
                    response.header(name)?.let { append("$name: $it\r\n") }
                }
                append("\r\n")
            }
            output.write(head.toByteArray())
            output.flush()
            if (sendBody) {
                val buffer = ByteArray(32768)
                val source = body.byteStream()
                while (scope.isCurrent) {
                    val count = source.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.flush()
            }
        }
    }

    override fun close() {
        server.close()
        scope.close()
        workers.shutdownNow()
        sockets.forEach { runCatching { it.close() } }
        resources.clear()
    }
}
