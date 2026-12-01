package com.nuvio.app.features.addons

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.test.assertNotNull

class AddonRequestCancellationTest {
    @Test fun textRequestStopsWhenTheCallerCancels() {
        checkCancellation { url -> httpGetText(url) }
    }

    @Test fun rawRequestStopsWhenTheCallerCancels() {
        checkCancellation { url ->
            httpRequestRaw("GET", url, emptyMap(), "", true, 1024, null)
        }
    }

    private fun checkCancellation(request: suspend (String) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("response").setBodyDelay(10, TimeUnit.SECONDS))
            val pending = launch { request(server.url("/addon").toString()) }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            withTimeout(2_000) { pending.cancelAndJoin() }
        }
    }
}
