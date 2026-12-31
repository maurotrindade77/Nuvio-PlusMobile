package com.nuvio.app.features.player

import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class PlaybackOpeningRangeTest {
    private fun client(root: HttpUrl? = null, scopeHeaders: Boolean = true) = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .readTimeout(5, TimeUnit.SECONDS)
        .apply { if (root != null) addInterceptor(MediaSourceOrigin(root, scopeHeaders)) }
        .addInterceptor(MediaRedirects()).build()

    private fun opening(url: HttpUrl) = Request.Builder().url(url).header("Range", "bytes=0-")
    private fun rejected() = MockResponse().setResponseCode(406)
    private fun redirect(url: HttpUrl) = MockResponse().setResponseCode(307).setHeader("Location", url)

    @Test fun media3DropsOnlyOpeningRangeAtResolvedDestination() {
        MockWebServer().use { resolver ->
            MockWebServer().use { destination ->
                val root = resolver.url("/start")
                resolver.enqueue(redirect(destination.url("/movie?ticket=fixture")))
                destination.enqueue(rejected().setBody("not media"))
                destination.enqueue(MockResponse().setBody("media"))
                val request = opening(root).header("Authorization", "private").header("Cookie", "private")
                    .header("Accept-Encoding", "identity").build()
                client(root).newCall(request).execute().use { assertEquals("media", it.body.string()) }
                assertEquals(1, resolver.requestCount)
                assertEquals(2, destination.requestCount)
                repeat(2) { index ->
                    val received = destination.takeRequest()
                    assertEquals("/movie?ticket=fixture", received.path)
                    assertEquals(if (index == 0) "bytes=0-" else null, received.getHeader("Range"))
                    assertEquals("identity", received.getHeader("Accept-Encoding"))
                    assertNull(received.getHeader("Authorization"))
                    assertNull(received.getHeader("Cookie"))
                }
            }
        }
    }

    @Test fun opening416DropsRangeOnceAtTheFinalOriginWithoutRestoringSecrets() {
        MockWebServer().use { resolver ->
            MockWebServer().use { destination ->
                val root = resolver.url("/media.mp4")
                resolver.enqueue(redirect(destination.url("/signed")))
                destination.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "Bytes */5"))
                destination.enqueue(MockResponse().setBody("movie"))
                val request = opening(root).header("Authorization", "private").header("Cookie", "secret").build()
                client(root).newCall(request).execute().use { assertEquals("movie", it.body.string()) }
                assertEquals(1, resolver.requestCount)
                assertEquals(2, destination.requestCount)
                repeat(2) { index ->
                    val received = destination.takeRequest()
                    assertEquals("/signed", received.path)
                    assertEquals(if (index == 0) "bytes=0-" else null, received.getHeader("Range"))
                    assertNull(received.getHeader("Authorization"))
                    assertNull(received.getHeader("Cookie"))
                }

                resolver.enqueue(MockResponse().setResponseCode(416))
                resolver.enqueue(MockResponse().setResponseCode(416))
                client(root).newCall(request).execute().use { assertEquals(416, it.code) }
                assertEquals(3, resolver.requestCount)
            }
        }
    }

    @Test fun emptyAmbiguousConditionalAndDelayed416ResponsesNeverTriggerAnotherGet() {
        MockWebServer().use { server ->
            val root = server.url("/movie.mp4")
            val media = client(root)
            fun single(request: Request.Builder, reply: MockResponse = MockResponse()) {
                val before = server.requestCount
                server.enqueue(reply.setResponseCode(416))
                media.newCall(request.build()).execute().use { assertEquals(416, it.code) }
                assertEquals(before + 1, server.requestCount)
            }
            single(opening(root), MockResponse().setHeader("Retry-After", "30"))
            single(opening(root), MockResponse().setHeader("WWW-Authenticate", "Basic"))
            single(opening(root), MockResponse().setHeader("Proxy-Authenticate", "Basic"))
            single(opening(root), MockResponse().setHeader("Content-Range", "bytes */0"))
            single(opening(root), MockResponse().setHeader("Content-Range", "bytes */9223372036854775808"))
            single(opening(root), MockResponse().setHeader("Content-Range", "bytes 0-9/100"))
            single(opening(root), MockResponse().addHeader("Content-Range", "bytes */1")
                .addHeader("Content-Range", "bytes */2"))
            single(opening(root).header("If-Range", "\"v1\""))
            single(opening(root).header("Range", "bytes=123-"))
            single(opening(root).header("Range", "bytes=0-8191"))
            single(opening(root).removeHeader("Range"))
        }
    }

    @Test fun media3ChecksTheActualRangeAfterAnOpeningFallback() {
        MockWebServer().use { server ->
            val root = server.url("/movie.mp4")
            val media = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .addInterceptor(MediaSourceOrigin(root))
                .addInterceptor(ProgressiveRangeCheck(root))
                .addInterceptor(MediaRedirects()).build()
            fun enqueue(code: Int, total: Int) {
                server.enqueue(MockResponse().setResponseCode(code))
                server.enqueue(MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-3/$total").setBody("data"))
            }
            for (code in listOf(406, 416)) {
                enqueue(code, 8)
                val error = assertFailsWith<MediaIntervalFailure> {
                    media.newCall(opening(root).build()).execute().close()
                }
                assertEquals(IntervalIssue.RANGE, error.reason)
            }
            enqueue(416, 4)
            media.newCall(opening(root).build()).execute().use { assertEquals("data", it.body.string()) }
            assertEquals(6, server.requestCount)
        }
    }

    @Test fun mpvRecoversOpening416AndReportsBodylessFailuresWithoutTruncation() {
        val mode = PlaybackHttpConfiguration(PlaybackHttpMode.AlwaysAllow)
        val scope = PlaybackHttpScope(mode, currentConfiguration = { mode })
        MockWebServer().use { source ->
            MpvSessionTransport(scope, client()) { true }.use { transport ->
                val media = transport.register(source.url("/movie").toString(), emptyMap(), playbackRoot = true)
                source.enqueue(MockResponse().setResponseCode(416))
                source.enqueue(MockResponse().setBody("movie"))
                source.enqueue(MockResponse().setResponseCode(403).setHeader("Content-Type", "text/html")
                    .setBody("private details"))
                source.enqueue(MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */5")
                    .setBody("bad seek"))
                val local = client()
                val request = opening(media.toHttpUrl())
                local.newCall(request.build()).execute().use { assertEquals("movie", it.body.string()) }
                local.newCall(request.build()).execute().use {
                    assertEquals(403, it.code)
                    assertEquals("0", it.header("Content-Length"))
                    assertEquals("", it.body.string())
                }
                local.newCall(request.header("Range", "bytes=25-").build()).execute().use {
                    assertEquals(416, it.code)
                    assertEquals("bytes */5", it.header("Content-Range"))
                    assertEquals("", it.body.string())
                }
                assertEquals(4, source.requestCount)
            }
        }
    }

    @Test fun mpvScopesRecoveryToMediaEvenWhenSubtitlesHaveNoExtension() {
        val mode = PlaybackHttpConfiguration(PlaybackHttpMode.AlwaysAllow)
        val scope = PlaybackHttpScope(mode, currentConfiguration = { mode })
        MockWebServer().use { source ->
            MpvSessionTransport(scope, client()) { true }.use { transport ->
                val media = transport.register(source.url("/video").toString(), emptyMap(), playbackRoot = true)
                val subtitle = transport.register(source.url("/track").toString(), emptyMap())
                source.enqueue(rejected())
                source.enqueue(MockResponse().setBody("movie"))
                source.enqueue(rejected())
                source.enqueue(MockResponse().setBody("unexpected"))
                val local = client()
                local.newCall(opening(media.toHttpUrl()).build()).execute().use { assertEquals("movie", it.body.string()) }
                local.newCall(opening(subtitle.toHttpUrl()).build()).execute().use { assertEquals(406, it.code) }
                assertEquals(3, source.requestCount)
            }
        }
    }

    @Test fun probesSeeksConditionsOtherClientsAndDenialsRemainSingleRequest() {
        MockWebServer().use { server ->
            val root = server.url("/media")
            val media = client(root)
            fun single(request: Request.Builder, response: MockResponse = rejected(), client: OkHttpClient = media) {
                val before = server.requestCount
                server.enqueue(response)
                client.newCall(request.build()).execute().close()
                assertEquals(before + 1, server.requestCount)
            }
            single(opening(root), MockResponse().setBody("media"))
            single(opening(root), MockResponse().setResponseCode(401))
            single(opening(root), MockResponse().setResponseCode(403))
            single(opening(root), rejected().setHeader("Retry-After", "5"))
            single(opening(root), rejected().setHeader("WWW-Authenticate", "Bearer"))
            single(opening(root).header("If-Range", "\"v1\""))
            single(opening(root).header("If-None-Match", "\"v1\""))
            single(opening(root).head())
            single(opening(root).post("field=1".toRequestBody()))
            single(opening(root).removeHeader("Range"))
            single(opening(root).header("Range", "bytes=0-127"))
            single(opening(root).header("Range", "bytes=123-"))
            single(opening(root).addHeader("Range", "bytes=0-"))
            single(opening(root), client = client())
            single(opening(root), client = client(root, scopeHeaders = false))
            single(opening(server.url("/other")))
        }
    }

    @Test fun retryDoesNotResetRedirectHistoryOrRepeatASecond406() {
        MockWebServer().use { server ->
            val root = server.url("/opening")
            val media = client(root)
            server.enqueue(rejected())
            server.enqueue(rejected())
            media.newCall(opening(root).build()).execute().use { assertEquals(406, it.code) }
            assertEquals(2, server.requestCount)
            server.enqueue(redirect(server.url("/second")))
            server.enqueue(rejected())
            server.enqueue(redirect(root))
            val failure = assertFailsWith<MediaTransportException> {
                media.newCall(opening(root).build()).execute().close()
            }
            assertEquals(MediaTransportFailure.RedirectLimit, failure.reason)
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun changeOfPolicyDuring406PreventsNewRequest() {
        MockWebServer().use { server ->
            val root = server.url("/movie")
            var config = PlaybackHttpConfiguration(PlaybackHttpMode.AlwaysAllow)
            PlaybackHttpScope(config, currentConfiguration = { config }).use { scope ->
                val media = client(root).newBuilder().addInterceptor { chain ->
                    chain.proceed(chain.request()).also { config = PlaybackHttpConfiguration(PlaybackHttpMode.Block) }
                }.build()
                server.enqueue(rejected())
                val request = opening(root).tag(PlaybackHttpScope::class.java, scope).build()
                val failure = assertFailsWith<MediaTransportException> { media.newCall(request).execute().close() }
                assertEquals(MediaTransportFailure.Revoked, failure.reason)
                assertEquals(1, server.requestCount)
            }
        }
    }
}
