package com.nuvio.app.features.player

import java.io.IOException
import kotlin.test.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class MpvSessionTransportTest {
    private val mode = PlaybackHttpConfiguration(PlaybackHttpMode.AlwaysAllow)
    private fun scope() = PlaybackHttpScope(mode, currentConfiguration = { mode })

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
}
