package com.nuvio.app.features.addons

import com.nuvio.app.features.player.PlaybackHttpPolicy
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AddonLoadComparisonTest {
    @Test fun sixConcurrentMetadataReads() = runBlocking {
        MockWebServer().use { server ->
            val release = java.util.concurrent.CountDownLatch(1)
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    return MockResponse().setHeader("Cache-Control", "no-store").setBody("{}")
                }
            }
            server.start()
            val requests = List(6) {
                async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { read(server, "meta/tv/item") }
            }
            release.countDown()
            requests.forEach { assertEquals("{}", it.await()) }
            println("readers=6 requests=${server.requestCount}")
            assertEquals(1, server.requestCount)
        }
    }

    private suspend fun read(server: MockWebServer, path: String): String {
        val url = server.url("/$path.json").toString()
        return if (path.startsWith("stream")) {
            fetchPlaybackAddonStreamsResponse(url, true, PlaybackHttpPolicy.state.value)
        } else fetchAddonResponseText(url, true)
    }

    private fun compare(status: Int, first: String) = runBlocking {
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                a.start()
                b.start()
                a.enqueue(MockResponse().setResponseCode(status).setHeader("Retry-After", "60"))
                repeat(5) { a.enqueue(MockResponse().setBody("{}")) }
                b.enqueue(MockResponse().setBody("{}"))
                assertFails { read(a, first) }
                val resources = listOf("catalog/tv/all", "meta/tv/one", "subtitles/tv/one", "manifest", "stream/tv/two")
                val successes = resources.count { runCatching { read(a, it) }.isSuccess }
                assertEquals("{}", read(b, "stream/tv/one"))
                println("status=$status first=$first requests=${a.requestCount} other=${b.requestCount} responses=$successes")
                assertEquals(1, a.requestCount)
                assertEquals(0, successes)
                assertEquals(1, b.requestCount)
            }
        }
    }

    @Test fun streamLimitsAllApiResources() = compare(429, "stream/tv/one")
    @Test fun catalogLimitsStreamsToo() = compare(503, "catalog/tv/news")

    @Test fun eventAndApiShareCooldownInBothDirections() = runBlocking {
        for (code in listOf(429, 503)) {
            MockWebServer().use { shared ->
                MockWebServer().use { independent ->
                    shared.start()
                    independent.start()
                    shared.enqueue(MockResponse().setResponseCode(code).setHeader("Retry-After", "60"))
                    repeat(3) { shared.enqueue(MockResponse().setBody("{}")) }
                    fun event(server: MockWebServer) = server.url("/player/tv/a.json").toString()
                    if (code == 429) assertFails { read(shared, "stream/tv/a") }
                    else assertFails { sendAddonEvent(event(shared)) }
                    assertFails { sendAddonEvent(event(shared)) }
                    assertFails { read(shared, "meta/tv/a") }
                    assertEquals(1, shared.requestCount)
                    repeat(2) {
                        independent.enqueue(MockResponse().setBody("{}"))
                        sendAddonEvent(event(independent))
                    }
                    assertEquals(2, independent.requestCount)
                    assertEquals("no-cache", independent.takeRequest().getHeader("Cache-Control"))
                }
            }
        }
    }
}
