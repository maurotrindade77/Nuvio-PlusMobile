package com.nuvio.app.features.addons

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class AddonTrafficTest {
    private fun OkHttpClient.call(server: MockWebServer) =
        newCall(Request.Builder().url(server.url("/")).build())

    @Test fun dateAndMissing429OnlyBlockTheRequestedOrigin() {
        val time = AtomicLong()
        val traffic = AddonTraffic(time::get) { 0L }
        val client = traffic.protect(OkHttpClient(), false)
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                a.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After","Thu, 01 Jan 1970 00:00:30 GMT"))
                a.enqueue(MockResponse().setResponseCode(429))
                a.enqueue(MockResponse().setBody("ok"))
                b.enqueue(MockResponse().setBody("ok"))
                client.call(a).execute().use { assertEquals(503, it.code) }
                client.call(b).execute().use { assertEquals(200, it.code) }
                time.set(29999)
                assertEquals(1L, assertFailsWith<AddonDeferred> { client.call(a).execute() }.waitMs)
                time.incrementAndGet()
                client.call(a).execute().use { assertEquals(429, it.code) }
                assertEquals(1000L, assertFailsWith<AddonDeferred> { client.call(a).execute() }.waitMs)
                time.addAndGet(1000)
                client.call(a).execute().close()
                assertEquals(3, a.requestCount)
                assertEquals(2L, traffic.counts(a.url("/")).deferred)
            }
        }
    }

    @Test fun unavailableWithoutUsableDeadlineBlocksOnlyItsOriginForFiveSeconds() {
        val time = AtomicLong(3_000L)
        val traffic = AddonTraffic(time::get)
        val base = OkHttpClient()
        val api = traffic.protect(base, false)
        val sources = traffic.protect(base, true)
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                a.enqueue(MockResponse().setResponseCode(503))
                a.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "invalid"))
                a.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "2"))
                a.enqueue(MockResponse().setBody("ok"))
                b.enqueue(MockResponse().setBody("independent"))
                sources.call(a).execute().use { assertEquals(503, it.code) }
                api.call(b).execute().use { assertEquals(200, it.code) }
                time.addAndGet(4999)
                assertEquals(1L, assertFailsWith<AddonDeferred> { api.call(a).execute() }.waitMs)
                time.incrementAndGet()
                api.call(a).execute().use { assertEquals(503, it.code) }
                assertEquals(5000L, assertFailsWith<AddonDeferred> { sources.call(a).execute() }.waitMs)
                time.addAndGet(5000)
                sources.call(a).execute().use { assertEquals(503, it.code) }
                assertEquals(2000L, assertFailsWith<AddonDeferred> { api.call(a).execute() }.waitMs)
                time.addAndGet(2000)
                api.call(a).execute().use { assertEquals(200, it.code) }
                assertEquals(4, a.requestCount)
                assertEquals(1, b.requestCount)
            }
        }
    }

    @Test fun delayedRedirectNeverReachesDestination() {
        val client = AddonTraffic().protect(OkHttpClient(), true)
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                b.enqueue(MockResponse().setBody("unused"))
                a.enqueue(MockResponse().setResponseCode(302).setHeader("Location", b.url("/")).setHeader("Retry-After", "10"))
                assertFailsWith<AddonDeferred> { client.call(a).execute() }
                assertEquals(0, b.requestCount)
            }
        }
    }

    @Test fun bothClientsShareHeaderLimitAndWindowWithoutBlockingMedia() {
        val time = AtomicLong()
        val traffic = AddonTraffic(time::get)
        val media = OkHttpClient()
        val api = listOf(traffic.protect(media, true), traffic.protect(media, false))
        val pool = Executors.newFixedThreadPool(5)
        val release = CountDownLatch(1)
        try {
            MockWebServer().use { server ->
                server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                        release.await(4, TimeUnit.SECONDS)
                        return MockResponse().setBody("ok")
                    }
                }
                val calls = List(5) { api[it % 2].call(server) }
                val results = calls.take(4).map { call -> pool.submit<Int> { call.execute().use { it.code } } }
                repeat(3) { assertNotNull(server.takeRequest(3, TimeUnit.SECONDS)) }
                assertNull(server.takeRequest(150, TimeUnit.MILLISECONDS))
                release.countDown()
                results.forEach { assertEquals(200, it.get(4, TimeUnit.SECONDS)) }
                val queued = pool.submit<Boolean> { runCatching { calls.last().execute().close() }.isFailure }
                media.call(server).execute().close()
                calls.last().cancel()
                assertTrue(queued.get(4, TimeUnit.SECONDS))
                assertEquals(5, server.requestCount)
                assertEquals(3, traffic.counts(server.url("/")).peak)
                time.set(1000)
                api.first().call(server).execute().close()
                assertEquals(6, server.requestCount)
            }
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }
}
