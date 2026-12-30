package com.nuvio.app.features.player

import androidx.media3.common.MimeTypes
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit
import kotlin.test.assertNotNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackTransportTest {
    @Test
    fun preservesCredentialsAtTheSameOriginAndRangeAtTheCdn() {
        MockWebServer().use { origin ->
            MockWebServer().use { cdn ->
                origin.enqueue(redirect("/media"))
                origin.enqueue(redirect(cdn.url("/segment").toString()))
                cdn.enqueue(MockResponse().setResponseCode(206).setBody("segment"))
                request(origin, "/start").use { assertEquals(206, it.code) }

                repeat(2) {
                    val received = origin.takeRequest()
                    assertEquals("Bearer synthetic", received.getHeader("Authorization"))
                    assertEquals("session=synthetic", received.getHeader("Cookie"))
                }
                val redirected = cdn.takeRequest()
                assertEquals("bytes=10-20", redirected.getHeader("Range"))
                assertNull(redirected.getHeader("Authorization"))
                assertNull(redirected.getHeader("Cookie"))
                assertNull(redirected.getHeader("X-Provider-Key"))
            }
        }
    }

    @Test
    fun defaultHeadersStayWithTheSourceWhenMedia3RequestsAnAbsoluteSegment() {
        MockWebServer().use { source ->
            MockWebServer().use { cdn ->
                cdn.enqueue(MockResponse().setBody("segment"))
                val client = builder().addInterceptor(MediaSourceOrigin(source.url("/master"))).build()
                val request = Request.Builder().url(cdn.url("/segment")).header("X-Provider-Key", "synthetic").build()
                client.newCall(request).execute().close()
                assertNull(cdn.takeRequest().getHeader("X-Provider-Key"))
                assertEquals(0, source.requestCount)
            }
        }
    }

    @Test
    fun rejectsInsecureResourceFromAnHttpsSourceBeforeNetworking() {
        MockWebServer().use { server ->
            val origin = server.url("/manifest").newBuilder().scheme("https").build()
            val client = builder().addInterceptor(MediaSourceOrigin(origin)).build()
            assertFailsWith<MediaTransportException> {
                client.newCall(Request.Builder().url(server.url("/segment")).build()).execute().close()
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun trustedHttpsUpgradePreservesRangeAndStopsDowngrade() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        MockWebServer().use { http ->
            MockWebServer().use { https ->
                https.useHttps(serverTls.sslSocketFactory(), false)
                http.enqueue(redirect(https.url("/upgrade").toString()))
                https.enqueue(MockResponse().setResponseCode(206).setBody("media"))
                https.enqueue(redirect(http.url("/downgrade").toString()))
                val client = builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
                val request = Request.Builder().url(http.url("/start"))
                    .header("Range", "bytes=10-20").header("X-Provider-Key", "synthetic").build()
                client.newCall(request).execute().use { assertEquals(206, it.code) }
                val upgraded = https.takeRequest()
                assertEquals("bytes=10-20", upgraded.getHeader("Range"))
                assertNull(upgraded.getHeader("X-Provider-Key"))
                assertFailsWith<MediaTransportException> {
                    client.newCall(Request.Builder().url(https.url("/next")).build()).execute().close()
                }
                assertEquals(1, http.requestCount)
            }
        }
    }

    @Test
    fun mediaClientUsesPlatformCertificateValidation() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverTls.sslSocketFactory(), false)
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            server.enqueue(MockResponse().setBody("media"))
            val client = PlayerPlaybackNetworking.playbackHttpClient.newBuilder().proxy(Proxy.NO_PROXY).build()
            val request = Request.Builder().url(server.url("/manifest").newBuilder().host("127.0.0.1").build()).build()
            val error = assertFailsWith<IOException> { client.newCall(request).execute().close() }
            assertTrue(generateSequence<Throwable>(error) { it.cause }.any { it is SSLException }, error.toString())
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun loopIgnoresFragmentsButNotPaths() {
        MockWebServer().use { server ->
            server.enqueue(redirect("/next"))
            server.enqueue(redirect("/start#again"))
            assertFailsWith<MediaTransportException> { request(server, "/start").close() }
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun getBodyOverridesStaleHeadersAndReroutesTheSameUrlWithoutAnotherProbe() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(redirect("/manifest"))
            server.enqueue(MockResponse().addHeader("Content-Type", "video/mp4").setBody("<MPD type='static'/>"))
            assertEquals(MimeTypes.APPLICATION_MPD, probeMimeType(server.url("/same").toString(), emptyMap()))
            server.enqueue(MockResponse().setResponseCode(206).addHeader("Content-Type", "application/dash+xml")
                .setBody(okio.Buffer().write(byteArrayOf(0,0,0,24)).writeUtf8("ftypisom")))
            assertEquals(MimeTypes.VIDEO_MP4, probeMimeType(server.url("/same").toString(), emptyMap()))
            assertEquals(3, server.requestCount)
            repeat(3) { assertEquals("GET", server.takeRequest().method) }
        }
    }

    @Test
    fun metadataFallbackWorksOnlyAfterAnInconclusiveProbe() = runBlocking {
        MockWebServer().use { server ->
            for (status in listOf(200, 405, 406, 416, 501)) {
                server.enqueue(MockResponse().setResponseCode(status).addHeader("Content-Type", "application/octet-stream"))
                server.enqueue(MockResponse().addHeader("Content-Type", "video/mp4"))
                assertEquals(MimeTypes.VIDEO_MP4, probeMimeType(server.url("/media").toString(), emptyMap()))
                assertEquals("GET", server.takeRequest().method)
                val head = server.takeRequest()
                assertEquals("HEAD", head.method)
                assertNull(head.getHeader("Range"))
            }
            for (status in listOf(405, 501)) {
                server.enqueue(MockResponse().setBody("unknown"))
                server.enqueue(MockResponse().setResponseCode(status))
                assertNull(probeMimeType(server.url("/media").toString(), emptyMap()))
            }
            assertEquals(14, server.requestCount)
        }
    }

    @Test
    fun denialOrServerWaitStopsTheProbe() = runBlocking {
        MockWebServer().use { server ->
            val cases = listOf(401, 403, 404, 429, 503).map { MockResponse().setResponseCode(it) } +
                listOf(MockResponse().setResponseCode(406).setHeader("Retry-After", "30"),
                    MockResponse().setResponseCode(416).setHeader("WWW-Authenticate", "Basic"),
                    MockResponse().setBody("partial").setHeader("Content-Length", "200")
                        .setHeader("Retry-After", "30")
                        .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_END))
            for ((index, reply) in cases.withIndex()) {
                server.enqueue(reply)
                assertNull(probeMimeType(server.url("/video.mp4").toString(), emptyMap()))
                assertEquals(index + 1, server.requestCount)
            }
        }
    }

    @Test
    fun redirectBudgetIsBounded() {
        MockWebServer().use { server ->
            repeat(10) { server.enqueue(redirect("/another/$it")) }
            assertFailsWith<MediaTransportException> { request(server, "/start").close() }
            assertEquals(9, server.requestCount)
        }
    }

    @Test
    fun genericContentTypeAndPartialBodyIdentifyHlsInOneGet() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206).addHeader("Content-Type", "text/plain")
                .setBody("\uFEFF#EXTM3U\r\n#EXT-X-STREAM-INF:BANDWIDTH=1000\r\nvideo.m3u8"))
            assertEquals(MimeTypes.APPLICATION_M3U8, probeMimeType(server.url("/playlist.txt").toString(), emptyMap()))
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("bytes=0-8191", get.getHeader("Range"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun cancellingProbeClosesTheInFlightCall() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("#EXTM3U").setBodyDelay(10, TimeUnit.SECONDS))
            val probe = launch(Dispatchers.Default) { probeMimeType(server.url("/media").toString(), emptyMap()) }
            assertEquals("GET", assertNotNull(server.takeRequest(3, TimeUnit.SECONDS)).method)
            probe.cancelAndJoin()
            assertEquals(1, server.requestCount)
            assertEquals(0, PlayerPlaybackNetworking.playbackHttpClient.dispatcher.queuedCallsCount())
            // The cancellation handler should close the body without waiting for the response delay.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (PlayerPlaybackNetworking.playbackHttpClient.dispatcher.runningCallsCount() != 0 &&
                System.nanoTime() < deadline
            ) {
                kotlinx.coroutines.delay(10)
            }
            assertEquals(0, PlayerPlaybackNetworking.playbackHttpClient.dispatcher.runningCallsCount())
        }
    }

    @Test
    fun fragmentInspectionSupportsDashAndRejectsOrdinaryM3uAndHtml() {
        val content = "\uFEFF<?xml version=\"1.0\"?><MPD type=\"static\">".encodeToByteArray()
        val backing = ByteArrayInputStream(content)
        val fragmented = object : InputStream() {
            override fun read(): Int = backing.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = backing.read(b, off, minOf(2, len))
        }
        assertEquals(MimeTypes.APPLICATION_MPD, ManifestPrefix.read(fragmented))
        assertNull(ManifestPrefix.read("#EXTM3U\n#EXTINF:10,Radio\nstation.mp3".byteInputStream()))
        assertNull(ManifestPrefix.read("<html>#EXTM3U\n#EXT-X-TARGETDURATION:5</html>".byteInputStream()))
        assertNull(ManifestPrefix.read(byteArrayOf(0, 1, 2, 3).inputStream()))
    }

    private fun request(server: MockWebServer, path: String) = builder().build().newCall(
        Request.Builder().url(server.url(path))
            .header("Authorization", "Bearer synthetic")
            .header("Cookie", "session=synthetic")
            .header("X-Provider-Key", "synthetic")
            .header("Range", "bytes=10-20")
            .build(),
    ).execute()

    private fun builder() = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(MediaRedirects())

    private fun redirect(target: String) = MockResponse().setResponseCode(307).addHeader("Location", target)
}
