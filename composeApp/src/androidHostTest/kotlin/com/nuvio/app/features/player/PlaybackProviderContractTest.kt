package com.nuvio.app.features.player

import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.nuvio.app.features.addons.fetchPlaybackAddonStreamsResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlaybackProviderContractTest {
    @Test
    fun adaptiveSiblingsReceiveOnlyPublicRoots() {
        okhttp3.OkHttp.initialize(RuntimeEnvironment.getApplication())
        val origin = Request.Builder().url("https://player.example.com/a").build().url
        fun request(url: String, referrer: String = "https://player.example.com/") = Request.Builder()
            .url(url).header("Origin", "https://player.example.com").header("Referer", referrer)
            .header("Cookie", "session=value").header("Authorization", "token").header("X-Private", "secret")
            .header("Range", "bytes=0-10").build().adaptiveHeaders(origin)
        val cdn = "https://cdn.example.com/variant"
        val result = request(cdn)
        assertEquals("https://player.example.com", result.header("Origin"))
        assertEquals("https://player.example.com/", result.header("Referer"))
        assertEquals("bytes=0-10", result.header("Range"))
        for (key in listOf("Cookie", "Authorization", "X-Private")) assertNull(result.header(key))
        for (target in listOf("https://example.com.invalid/", "http://cdn.example.com/", "https://cdn.example.com:8443/")) {
            assertNull(request(target).header("Referer"))
            assertNull(request(target).header("Origin"))
        }
        for (value in listOf("https://player.example.com/?key=x", "https://player.example.com/private",
            "https://x@player.example.com/", "https://other.example.org/")) {
            assertNull(request(cdn, value).header("Referer"))
        }
    }

    @Test fun previewRequiresFreshNetworkAndDoesNotReplaceCache() = runBlocking {
        AddonHttpClientProvider.initialize(RuntimeEnvironment.getApplication())
        MockWebServer().use { server ->
            val url = server.url("/stream/tv/Test.json").toString()
            for (value in listOf("old", "fresh", "unexpected")) {
                server.enqueue(MockResponse().setHeader("Cache-Control", "max-age=600").setBody(value))
            }
            assertEquals("old", load(url))
            assertEquals("fresh", kotlinx.coroutines.withContext(LiveLookup) { load(url) })
            assertEquals("old", load(url))
            assertEquals(2, server.requestCount)
            server.takeRequest()
            assertEquals("no-cache, no-store", server.takeRequest().getHeader("Cache-Control"))
        }
    }

    @Test fun previewPreservesServerDeadlineForPlayer() = runBlocking {
        MockWebServer().use { server ->
            val url = server.url("/stream/tv/slow.json").toString()
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "20"))
            val wait = assertFailsWith<com.nuvio.app.features.addons.AddonDeferred> {
                kotlinx.coroutines.withContext(LiveLookup) { load(url) }
            }
            assertEquals(20_000L, wait.waitMs)
            assertEquals(1, server.requestCount)
        }
    }

    private suspend fun load(url: String) =
        fetchPlaybackAddonStreamsResponse(url, false, PlaybackHttpPolicy.state.value)

    @Test fun cacheRevalidationNeedsMatchingStoredRepresentation() = runBlocking {
        AddonHttpClientProvider.initialize(RuntimeEnvironment.getApplication())
        MockWebServer().use { server ->
            val url = server.url("/stream/movie/fixture.json").toString()
            val payload = """{"streams":[{"url":"https://media.example/video"}]}"""
            server.enqueue(MockResponse().setHeader("ETag","\"v1\"").setHeader("Cache-Control","max-age=0").setBody(payload))
            server.enqueue(MockResponse().setResponseCode(304))
            server.enqueue(MockResponse().setResponseCode(304))
            assertEquals(payload,load(url))
            assertEquals(payload,load(url))
            assertNull(server.takeRequest().getHeader("If-None-Match"))
            assertEquals("\"v1\"",server.takeRequest().getHeader("If-None-Match"))
            assertFails { load(server.url("/stream/movie/different.json").toString()) }
            assertEquals(3,server.requestCount)
        }
    }

    @Test fun errorsNeverBecomePlayableResultsAndCancellationDiscardsLateReply() = runBlocking {
        MockWebServer().use { server ->
            val url = server.url("/stream/series/fixture.json").toString()
            for (code in listOf(401,403,404,410)) {
                server.enqueue(MockResponse().setResponseCode(code).setHeader("Retry-After","30").setBody("""{"streams":[]}"""))
                assertFails { load(url) }
                assertNotNull(server.takeRequest(3,TimeUnit.SECONDS))
            }
            assertEquals(4,server.requestCount)
            server.enqueue(MockResponse().setBodyDelay(1,TimeUnit.SECONDS).setBody("""{"streams":[]}"""))
            val late = async(Dispatchers.IO) { load(url) }
            assertNotNull(server.takeRequest(3,TimeUnit.SECONDS))
            late.cancelAndJoin()
            assertTrue(late.isCancelled)
        }
    }

    @Test fun retryAfterStopsTheNextLookupBeforeTransmission() = runBlocking {
        for (code in listOf(429, 503)) {
            MockWebServer().use { server ->
                val url = server.url("/stream/tv/id.json").toString()
                server.enqueue(MockResponse().setResponseCode(code).setHeader("Retry-After", "30"))
                server.enqueue(MockResponse().setBody("{}"))
                assertFails { load(url) }
                assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
                assertFails { load(url) }
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun fragmentOnlyChangeAndRepeatedLinksCannotRenewTheSameFailure() {
        val budget = PlaybackLinkRenewal { 90000L }
        val url = "https://media.example/video?ticket=first"
        assertTrue(budget.begin("$url#start"))
        assertFalse(budget.accepts(url))
        assertFalse(budget.accepts("$url#other"))
        assertTrue(budget.accepts("https://media.example/video?ticket=next"))
        assertFalse(budget.begin(url))
    }
}
