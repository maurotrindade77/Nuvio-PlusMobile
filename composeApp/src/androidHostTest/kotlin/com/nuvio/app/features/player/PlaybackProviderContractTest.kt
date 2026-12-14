package com.nuvio.app.features.player

import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.nuvio.app.features.addons.fetchPlaybackAddonStreamsResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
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
            for (code in listOf(401,403,404,410,429,503)) {
                server.enqueue(MockResponse().setResponseCode(code).setHeader("Retry-After","30").setBody("""{"streams":[]}"""))
                assertFails { load(url) }
                assertNotNull(server.takeRequest(3,TimeUnit.SECONDS))
            }
            assertEquals(6,server.requestCount)
            server.enqueue(MockResponse().setBodyDelay(1,TimeUnit.SECONDS).setBody("""{"streams":[]}"""))
            val late = async(Dispatchers.IO) { load(url) }
            assertNotNull(server.takeRequest(3,TimeUnit.SECONDS))
            late.cancelAndJoin()
            assertTrue(late.isCancelled)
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
