package com.nuvio.app.features.player

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import kotlin.test.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.source

class MpvSessionTransportTest {
    private val mode = PlaybackHttpConfiguration(PlaybackHttpMode.AlwaysAllow)
    private fun scope() = PlaybackHttpScope(mode, currentConfiguration = { mode })

    // The server deliberately holds the remaining bytes until the assertion completes.
    // No sleep or throughput estimate is needed to distinguish forwarding from buffering.
    private fun withStalledBody(
        firstBlock: ByteArray = "a".repeat(1024).toByteArray(),
        check: (MpvSessionTransport, BufferedSource, Socket) -> Unit,
    ) {
        val scope = scope()
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dispatcher(scope.dispatcher).build()
        val address = InetAddress.getByName("127.0.0.1")
        fun BufferedSource.headers(): String {
            val first = readUtf8LineStrict()
            while (readUtf8LineStrict().isNotEmpty()) { /* discard header fields */ }
            return first
        }
        ServerSocket(0, 1, address).use { server ->
            server.soTimeout = 5000
            MpvSessionTransport(scope, client) { true }.use { transport ->
                val route = transport.register("http://127.0.0.1:${server.localPort}/video", emptyMap()).toHttpUrl()
                Socket(address, route.port).use { player ->
                    player.soTimeout = 5000
                    val request = "GET ${route.encodedPath} HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"
                    player.getOutputStream().write(request.toByteArray())
                    server.accept().use { peer ->
                        peer.soTimeout = 5000
                        assertEquals("GET /video HTTP/1.1", peer.source().buffer().headers())
                        peer.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\n" +
                            "Content-Length: 65536\r\n\r\n").toByteArray() + firstBlock)
                        val stream = player.source().buffer()
                        assertEquals("HTTP/1.1 200 Media", stream.headers())
                        assertEquals(0, scope.dispatcher.runningCallsCount())
                        check(transport, stream, peer)
                    }
                }
            }
        }
    }

    @Test fun shortFirstBlockReachesPlayerBeforeNextBlockOrEndOfFile() {
        withStalledBody { _, stream, _ ->
            assertEquals("a".repeat(1024), stream.readUtf8(1024L))
        }
    }

    @Test fun tinyBinaryHeadersReachMpvWithoutWaitingForAnotherPacket() {
        val tsPacket = byteArrayOf(0x47, 0x40, 0x00, 0x10) + ByteArray(184)
        val ebml = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte())
        val boxes = listOf("ftyp", "styp", "moof", "moov", "mdat").map {
            byteArrayOf(0, 0, 0, 32) + it.encodeToByteArray()
        }
        for (bytes in boxes + listOf(tsPacket, ebml)) {
            withStalledBody(bytes) { _, stream, _ ->
                assertContentEquals(bytes, stream.readByteArray(bytes.size.toLong()))
            }
        }
    }

    @Test fun misleadingVideoMetadataCannotExposePlaylistAddresses() {
        MockWebServer().use { origin ->
            val client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
            MpvSessionTransport(scope(), client) { true }.use { transport ->
                val route = transport.register(origin.url("/video.mp4").toString(), emptyMap())
                val request = Request.Builder().url(route).build()
                val remote = origin.url("/child.m3u8?token=example")
                origin.enqueue(MockResponse().setHeader("Content-Type", "video/mp4")
                    .setChunkedBody("\uFEFF   #EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\n$remote\n", 1))
                client.newCall(request).execute().use {
                    assertEquals(200, it.code)
                    val data = it.body.string()
                    assertTrue(data.startsWith("#EXTM3U"))
                    assertFalse("token" in data)
                    assertFalse(remote.toString() in data)
                }
                origin.enqueue(MockResponse().setHeader("Content-Type", "video/mp4")
                    .setBody("   <ftyp>not a media file</ftyp>"))
                client.newCall(request).execute().use { assertEquals(415, it.code) }
                assertEquals(2, origin.requestCount)
            }
        }
    }

    @Test fun closingSessionCancelsStalledBodyAfterDispatcherFinished() {
        withStalledBody { transport, _, peer ->
            transport.close()
            // Either a clean EOF or a reset closes the remote stream. A timeout fails the test.
            try {
                assertEquals(-1, peer.getInputStream().read())
            } catch (_: SocketException) {
                // Connection reset by peer.
            }
        }
    }

    private val media = byteArrayOf(0, 0, 0, 32) + "ftyp".encodeToByteArray() + ByteArray(8192) { it.toByte() }
    private val cut = 2048
    private val version = "\"stable\""

    private fun interruptedBody(partial: Boolean = true) = MockResponse()
        .setHeader("Content-Type", "video/mp4").setHeader("ETag", version)
        .setBody(Buffer().write(media, 0, cut)).setHeader("Content-Length", media.size)
        .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END).apply {
            if (partial) setResponseCode(206).setHeader("Content-Range", "bytes 0-${media.lastIndex}/${media.size}")
            else setHeader("Accept-Ranges", "bytes")
        }
    private fun remainder() = MockResponse().setResponseCode(206).setHeader("ETag", version)
        .setHeader("Content-Range", "bytes $cut-${media.lastIndex}/${media.size}")
        .setBody(Buffer().write(media, cut, media.size - cut))
    private fun recoveryClient() = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).retryOnConnectionFailure(false)
        .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).addInterceptor(MediaRedirects()).build()

    @Test fun interruptedMpvOpeningCompletesAtFinalUrlWithoutReplayingCredentials() {
        MockWebServer().use { origin ->
            MockWebServer().use { cdn ->
                val client = recoveryClient()
                MpvSessionTransport(scope(), client) { true }.use { transport ->
                    val route = transport.register(origin.url("/resolve").toString(),
                        mapOf("Authorization" to "private", "Cookie" to "private"), playbackRoot = true)
                    for (partial in listOf(true, false)) {
                        origin.enqueue(MockResponse().setResponseCode(307).setHeader("Location", cdn.url("/movie?x=1")))
                        cdn.enqueue(interruptedBody(partial))
                        cdn.enqueue(remainder())
                        val req = Request.Builder().url(route).apply { if (partial) header("Range", "bytes=0-") }.build()
                        client.newCall(req).execute().use { reply ->
                            assertEquals(if (partial) 206 else 200, reply.code)
                            assertEquals(media.size.toLong(), reply.body.contentLength())
                            assertContentEquals(media, reply.body.bytes())
                        }
                        assertEquals("private", origin.takeRequest().getHeader("Authorization"))
                        repeat(2) { index ->
                            val request = cdn.takeRequest()
                            assertEquals("/movie?x=1", request.path)
                            assertEquals(if (index == 1) "bytes=$cut-" else if (partial) "bytes=0-" else null,
                                request.getHeader("Range"))
                            assertEquals(if (index == 1) version else null, request.getHeader("If-Range"))
                            assertEquals("identity", request.getHeader("Accept-Encoding"))
                            assertNull(request.getHeader("Cookie"))
                            assertNull(request.getHeader("Authorization"))
                        }
                    }
                }
                assertEquals(2, origin.requestCount)
                assertEquals(4, cdn.requestCount)
            }
        }
    }

    @Test fun interruptedMpvRejectsChangedOrMismatchedBytesAndNeverRetriesTwice() {
        MockWebServer().use { server ->
            val client = recoveryClient()
            MpvSessionTransport(scope(), client) { true }.use { transport ->
                val route = transport.register(server.url("/v").toString(), emptyMap(), playbackRoot = true)
                val req = Request.Builder().url(route).header("Range", "bytes=0-").build()
                val replies = listOf(
                    remainder().setHeader("ETag", "\"other\""),
                    remainder().addHeader("ETag", version),
                    remainder().setHeader("Content-Range", "bytes 0-${media.lastIndex}/${media.size}"),
                    remainder().setHeader("Content-Range", "bytes $cut-${media.lastIndex}/${media.size + 1}"),
                    remainder().setHeader("Content-Encoding", "gzip"),
                    remainder().setResponseCode(200),
                    MockResponse().setResponseCode(403),
                    MockResponse().setResponseCode(307).setHeader("Location", "/changed"),
                    remainder().setBody("cut").setHeader("Content-Length", media.size - cut)
                        .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END),
                )
                for (reply in replies) {
                    val before = server.requestCount
                    server.enqueue(interruptedBody())
                    server.enqueue(reply)
                    assertFailsWith<IOException> {
                        client.newCall(req).execute().use { it.body.bytes() }
                    }
                    assertEquals(before + 2, server.requestCount)
                }
            }
        }
    }

    @Test fun interruptedMpvSkipsUnverifiedFilesTracksAndNonOpeningRequests() {
        MockWebServer().use { server ->
            val client = recoveryClient()
            MpvSessionTransport(scope(), client) { true }.use { transport ->
                val media = transport.register(server.url("/v").toString(), emptyMap(), playbackRoot = true)
                val subtitle = transport.register(server.url("/s").toString(), emptyMap())
                fun once(reply: MockResponse, route: String = media, range: String = "bytes=0-") {
                    val before = server.requestCount
                    server.enqueue(reply)
                    val req = Request.Builder().url(route).header("Range", range).build()
                    assertFailsWith<IOException> { client.newCall(req).execute().use { it.body.bytes() } }
                    assertEquals(before + 1, server.requestCount)
                }
                once(interruptedBody().setHeader("ETag", "W/$version"))
                once(interruptedBody().removeHeader("ETag"))
                once(interruptedBody().setHeader("Retry-After", "30"))
                once(interruptedBody(), subtitle)
                once(interruptedBody(), range = "bytes=100-")
                once(interruptedBody(), range = "bytes=0-4095")
                once(interruptedBody(false), range = "bytes=0-")
            }
        }
    }

    private fun slice(first: Int, last: Int, interrupt: Boolean = false) = MockResponse()
        .setResponseCode(206).setHeader("ETag", version)
        .setHeader("Content-Range", "bytes $first-$last/${media.size}")
        .setBody(Buffer().write(media, first, if (interrupt) cut else last - first + 1))
        .setHeader("Content-Length", last - first + 1).apply {
            if (interrupt) setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
        }

    @Test fun progressiveSeekBoundedOpeningPreservesBothEnds() {
        MockWebServer().use { server ->
            val client = recoveryClient()
            MpvSessionTransport(scope(), client) { true }.use { transport ->
                val route = transport.register(server.url("/video").toString(), emptyMap(), playbackRoot = true)
                val req = Request.Builder().url(route).header("Range", "bytes=0-4095").build()
                server.enqueue(slice(0, 4095, interrupt = true))
                server.enqueue(slice(cut, 4095))
                client.newCall(req).execute().use {
                    assertEquals("bytes 0-4095/${media.size}", it.header("Content-Range"))
                    assertContentEquals(media.copyOfRange(0, 4096), it.body.bytes())
                }
                assertEquals(2, server.requestCount)
                assertEquals("bytes=0-4095", server.takeRequest().getHeader("Range"))
                val resume = server.takeRequest()
                assertEquals("bytes=$cut-4095", resume.getHeader("Range"))
                assertEquals(version, resume.getHeader("If-Range"))
            }
        }
    }

    @Test fun progressiveSeekRejoinsAtAbsoluteByteWithoutReplayingTheResolver() {
        MockWebServer().use { origin ->
            MockWebServer().use { cdn ->
                val client = recoveryClient()
                MpvSessionTransport(scope(), client) { true }.use { transport ->
                    val route = transport.register(origin.url("/resolve").toString(),
                        mapOf("Cookie" to "private", "Authorization" to "secret"), playbackRoot = true)
                    fun read(range: String): ByteArray {
                        origin.enqueue(MockResponse().setResponseCode(302).setHeader("Location", cdn.url("/resolved")))
                        val req = Request.Builder().url(route).header("Range", "bytes=$range").build()
                        return client.newCall(req).execute().use { it.body.bytes() }
                    }
                    cdn.enqueue(slice(0, 127))
                    assertContentEquals(media.copyOf(128), read("0-127"))
                    val first = 113
                    for (end in listOf("6200", "")) {
                        val last = end.toIntOrNull() ?: media.lastIndex
                        cdn.enqueue(slice(first, last, interrupt = true))
                        cdn.enqueue(slice(first + cut, last))
                        assertContentEquals(media.copyOfRange(first, last + 1), read("$first-$end"))
                    }
                    assertEquals(3, origin.requestCount)
                    assertEquals(5, cdn.requestCount)
                    assertEquals("bytes=0-127", cdn.takeRequest().getHeader("Range"))
                    for (end in listOf("6200", "")) {
                        assertEquals("bytes=$first-$end", cdn.takeRequest().getHeader("Range"))
                        val retry = cdn.takeRequest()
                        assertEquals("/resolved", retry.path)
                        assertEquals("bytes=${first + cut}-$end", retry.getHeader("Range"))
                        assertEquals(version, retry.getHeader("If-Range"))
                        assertNull(retry.getHeader("Authorization"))
                        assertNull(retry.getHeader("Cookie"))
                    }
                }
            }
        }
    }

    @Test fun progressiveSeekNeedsBinaryProofForTheSameFileAndCapability() {
        MockWebServer().use { server ->
            val client = recoveryClient()
            MpvSessionTransport(scope(), client) { true }.use { transport ->
                val route = transport.register(server.url("/video").toString(), emptyMap(), playbackRoot = true)
                val other = transport.register(server.url("/other").toString(), emptyMap(), playbackRoot = true)
                fun request(path: String, range: String) = Request.Builder().url(path).header("Range", "bytes=$range").build()
                fun denied(path: String, interrupted: MockResponse) {
                    val before = server.requestCount
                    server.enqueue(interrupted)
                    assertFailsWith<IOException> {
                        client.newCall(request(path, "100-5000")).execute().use { it.body.bytes() }
                    }
                    assertEquals(before + 1, server.requestCount)
                }
                fun seek() = slice(100, 5000, interrupt = true)
                denied(route, seek())
                server.enqueue(slice(0, 127))
                client.newCall(request(route, "0-127")).execute().use { it.body.bytes() }
                denied(other, seek())
                denied(route, seek().setHeader("ETag", "\"new\""))
                denied(route, seek().setHeader("Content-Range", "bytes 100-5000/${media.size + 1}"))
                denied(route, seek().setHeader("Retry-After", "3"))
                denied(route, slice(101, 5001, interrupt = true))
                denied(route, seek().setHeader("Content-Type", "video/mp2t"))
            }
        }
    }

    @Test fun progressiveSeekRejectsExtraBytesAndStopsAfterOneRetry() {
        MockWebServer().use { server ->
            val client = recoveryClient()
            MpvSessionTransport(scope(), client) { true }.use { transport ->
                val route = transport.register(server.url("/video").toString(), emptyMap(), playbackRoot = true)
                val request = Request.Builder().url(route).header("Range", "bytes=0-5119").build()
                for (second in listOf(slice(cut, 5120), slice(cut, 5119, interrupt = true))) {
                    val before = server.requestCount
                    server.enqueue(slice(0, 5119, interrupt = true))
                    server.enqueue(second)
                    assertFailsWith<IOException> { client.newCall(request).execute().use { it.body.bytes() } }
                    assertEquals(before + 2, server.requestCount)
                }
            }
        }
    }

    @Test fun capabilityForwardsOnlyRegisteredResourcesAndKeepsRanges() {
        MockWebServer().use { origin ->
            MockWebServer().use { destination ->
                val scope = scope()
                val upstream = OkHttpClient.Builder().dispatcher(scope.dispatcher).followRedirects(false)
                    .addInterceptor(MediaRedirects()).build()
                val local = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
                fun read(url: String) = local.newCall(Request.Builder().url(url).header("Range", "bytes=20-23")
                    .header("X-Injected", "bad").build()).execute().use {
                    assertEquals(206, it.code)
                    assertEquals("bytes 20-23/50", it.header("Content-Range"))
                    it.body.string()
                }
                val headers = mapOf("Authorization" to "fixture", "Cookie" to "test", "Referer" to "origin")
                val route = MpvSessionTransport(scope, upstream) { true }.use { transport ->
                    val route = transport.register(origin.url("/signed?token=example").toString(), headers)
                    assertFalse(route.contains("token"))
                    assertFailsWith<IOException> { read("$route?target=other") }
                    assertEquals(0, origin.requestCount)
                    origin.enqueue(MockResponse().setResponseCode(307).setHeader("Location", destination.url("/new")))
                    destination.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 20-23/50").setBody("data"))
                    assertEquals("data", read(route))
                    val first = origin.takeRequest()
                    val next = destination.takeRequest()
                    for ((key, value) in headers) {
                        assertEquals(value, first.getHeader(key))
                        assertNull(next.getHeader(key))
                    }
                    assertNull(first.getHeader("X-Injected"))
                    assertEquals("bytes=20-23", next.getHeader("Range"))
                    route
                }
                assertFalse(scope.isCurrent)
                assertFailsWith<IOException> { read(route) }
            }
        }
    }

    @Test fun rejectsLoopbackAndUnregisteredOrRevokedDestinations() {
        val scope = scope()
        MpvSessionTransport(scope, OkHttpClient()).use { transport ->
            for (bad in listOf("127.0.0.1", "localhost", "[::1]", "127.1", "127.0.0.2", "2130706433")) {
                assertFailsWith<IllegalArgumentException> { transport.register("http://$bad/resource", emptyMap()) }
            }
            scope.close()
            assertFailsWith<MediaTransportException> { transport.register("https://media.example/test", emptyMap()) }
        }
    }

    @Test fun lateRenditionsReturnToOriginWithoutSharingSecretsAndStopAtRevocation() {
        val servers = List(4) { MockWebServer() }
        try {
            var current = mode
            val scope = PlaybackHttpScope(mode, currentConfiguration = { current })
            val client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
            fun body(url: String) = client.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }
            val headers = mapOf("Cookie" to "private","Authorization" to "secret","X-Token" to "token")
            MpvSessionTransport(scope,client) { true }.use { transport ->
                val root = transport.register(servers.first().url("/stable").toString(),headers)
                var resource = root
                for ((step, index) in listOf(0,2,1,3,0).withIndex()) {
                    val server = servers[index]
                    val next = servers[listOf(2,1,3,0,1)[step]].url("/rendition$step")
                    server.enqueue(MockResponse().setHeader("Content-Type","video/mp4").setBody(
                        "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=500000\n$next\n"))
                    resource = body(resource).trim().substringAfterLast('\n')
                    val request = server.takeRequest()
                    for ((key,value) in headers) assertEquals(if (index == 0) value else null,request.getHeader(key))
                }
                servers.first().enqueue(MockResponse().setBody("binary progressive data"))
                assertEquals("binary progressive data",body(root))
                current = PlaybackHttpConfiguration(PlaybackHttpMode.Block)
                assertFailsWith<IOException> { body(resource) }
                assertEquals(1,servers[1].requestCount)
            }
        } finally {
            servers.forEach { it.shutdown() }
        }
    }
}
