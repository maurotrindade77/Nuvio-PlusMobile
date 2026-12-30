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
