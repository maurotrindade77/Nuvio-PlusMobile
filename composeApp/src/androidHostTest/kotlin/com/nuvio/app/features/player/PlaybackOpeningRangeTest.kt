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
