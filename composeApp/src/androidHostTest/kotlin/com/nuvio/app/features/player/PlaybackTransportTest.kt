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
    fun authorizedHttpsDowngradeKeepsRangeAndDropsPrivateHeadersAndQuery() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        MockWebServer().use { http ->
            MockWebServer().use { https ->
                https.useHttps(serverTls.sslSocketFactory(), false)
                https.enqueue(redirect(http.url("/episode?format=mp4").toString()))
                http.enqueue(MockResponse().setResponseCode(206).setBody("media"))
                val client = builder(allowHttp = { true })
                    .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
                    .build()
                val request = Request.Builder().url(https.url("/start?token=synthetic"))
                    .header("Authorization", "Bearer synthetic").header("Cookie", "private=synthetic")
                    .header("X-Provider-Key", "synthetic").header("Range", "bytes=10-20").build()
                client.newCall(request).execute().use { assertEquals(206, it.code) }
                val initial = https.takeRequest()
                assertEquals("Bearer synthetic", initial.getHeader("Authorization"))
                val redirected = http.takeRequest()
                assertEquals("/episode?format=mp4", redirected.path)
                assertEquals("bytes=10-20", redirected.getHeader("Range"))
                assertNull(redirected.getHeader("Authorization"))
                assertNull(redirected.getHeader("Cookie"))
                assertNull(redirected.getHeader("X-Provider-Key"))
            }
        }
    }

    @Test
    fun authorizedLateHttpResourceUsesOnlyPublicHeadersAndCanBeBlockedAgain() {
        MockWebServer().use { server ->
            var allow = true
            val origin = server.url("/manifest").newBuilder().scheme("https").build()
            val client = builder().addInterceptor(MediaSourceOrigin(origin) { allow }).build()
            val request = Request.Builder().url(server.url("/segment"))
                .header("X-Provider-Key", "synthetic")
                .header("Range", "bytes=10-20").build()

            server.enqueue(MockResponse().setResponseCode(206).setBody("media"))
            client.newCall(request).execute().use { assertEquals(206, it.code) }
            val received = server.takeRequest()
            assertEquals("bytes=10-20", received.getHeader("Range"))
            assertNull(received.getHeader("X-Provider-Key"))

            allow = false
            assertFailsWith<MediaTransportException> { client.newCall(request).execute().close() }
            assertEquals(1, server.requestCount)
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
    fun redirectBudgetIsBounded() {
        MockWebServer().use { server ->
            repeat(10) { server.enqueue(redirect("/another")) }
            assertFailsWith<MediaTransportException> { request(server, "/start").close() }
            assertEquals(9, server.requestCount)
        }
    }

    @Test
    fun genericHeadAndPartialBodyIdentifyHlsInOneGet() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().addHeader("Content-Type", "text/plain"))
            server.enqueue(MockResponse().setResponseCode(206)
                .setBody("\uFEFF#EXTM3U\r\n#EXT-X-STREAM-INF:BANDWIDTH=1000\r\nvideo.m3u8"))
            assertEquals(MimeTypes.APPLICATION_M3U8, probeMimeType(server.url("/playlist.txt").toString(), emptyMap()))
            assertEquals("HEAD", server.takeRequest().method)
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("bytes=0-8191", get.getHeader("Range"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun cancellingProbeClosesTheInFlightCall() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().addHeader("Content-Type", "text/plain"))
            server.enqueue(MockResponse().setBody("#EXTM3U").setBodyDelay(10, TimeUnit.SECONDS))
            val probe = launch(Dispatchers.Default) { probeMimeType(server.url("/media").toString(), emptyMap()) }
            assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            probe.cancelAndJoin()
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

    private fun builder(allowHttp: () -> Boolean = { false }) = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(MediaRedirects(allowHttp))

    private fun redirect(target: String) = MockResponse().setResponseCode(307).addHeader("Location", target)
}
