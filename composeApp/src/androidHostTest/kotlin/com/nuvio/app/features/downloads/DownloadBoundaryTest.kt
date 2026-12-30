package com.nuvio.app.features.downloads

import java.io.File
import java.net.Proxy
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34, 36])
class DownloadBoundaryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val client = downloadHttpClient.newBuilder().proxy(Proxy.NO_PROXY).build()

    private suspend fun get(item: DownloadItem, dir: File = temporary.newFolder(), validator: String? = null) =
        transferAndroidDownload(item, dir, validator, client, onHeaders = { _, _ -> }, onProgress = { _, _ -> })

    @Test fun eightHopsAllowedNinthAndDuplicateDestinationsRejected(): Unit = runBlocking {
        MockWebServer().use { server ->
            for (count in 8..9) {
                val before = server.requestCount
                repeat(count) {
                    server.enqueue(MockResponse().setResponseCode(listOf(301, 302, 303, 307, 308)[it % 5])
                        .addHeader("Location", "/clip?i=$it#skip"))
                }
                val item = downloadItem(server.url("/clip").toString())
                if (count == 8) {
                    server.enqueue(videoResponse())
                    assertContentEquals(testClip(), get(item).readBytes())
                } else {
                    assertEquals(DownloadRedirectException.Reason.LoopOrLimit,
                        assertFailsWith<DownloadRedirectException> { get(item) }.reason)
                }
                assertEquals(9, server.requestCount - before)
            }
            server.enqueue(MockResponse().setResponseCode(302)
                .addHeader("Location", "/one").addHeader("Location", "/two"))
            assertEquals(DownloadRedirectException.Reason.Invalid, assertFailsWith<DownloadRedirectException> {
                get(downloadItem(server.url("/clip").toString()))
            }.reason)
        }
    }

    @Test fun privateHeadersStayDroppedEvenWhenReturningToOriginalPort(): Unit = runBlocking {
        MockWebServer().use { source ->
            MockWebServer().use { other ->
                source.enqueue(MockResponse().setResponseCode(302).addHeader("Location", other.url("/link")))
                other.enqueue(MockResponse().setResponseCode(307).addHeader("Location", source.url("/cdn")))
                source.enqueue(videoResponse())
                val headers = mapOf("Authorization" to "private", "Cookie" to "private",
                    "Referer" to "private", "Accept" to "video/mp4; id=private", "X-Key" to "private")
                get(downloadItem(source.url("/start").toString()).copy(sourceHeaders = headers))
                assertEquals("private", source.takeRequest().getHeader("Authorization"))
                for (request in listOf(other.takeRequest(), source.takeRequest())) {
                    assertEquals("GET", request.method)
                    headers.keys.forEach { assertNull(request.getHeader(it), it) }
                }
            }
        }
    }

    @Test fun unverifiedPartialNeverAppendsAndRetriesOnlyFinalDestination(): Unit = runBlocking {
        for ((saved, current) in listOf(null to null, "\"one\"" to null, null to "\"new\"", "\"old\"" to "W/\"old\"")) {
            MockWebServer().use { server ->
                val dir = temporary.newFolder()
                val item = downloadItem(server.url("/resolve").toString())
                File(dir, "${item.fileName}.part").writeText("bad")
                server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/file"))
                if (saved != null) {
                    server.enqueue(MockResponse().setResponseCode(206).setBody("def")
                        .addHeader("Content-Range", "bytes 3-5/6").apply { if (current != null) addHeader("ETag", current) })
                }
                server.enqueue(MockResponse().setBody("abcdef").apply { if (current != null) addHeader("ETag", current) })
                assertEquals("abcdef", get(item, dir, saved).readText())
                assertEquals(if (saved != null) 3 else 2, server.requestCount)
                val resolve = server.takeRequest()
                assertEquals("/resolve", resolve.path)
                assertEquals(if (saved == null) null else "bytes=3-", resolve.getHeader("Range"))
                if (saved != null) assertEquals("/file", server.takeRequest().path)
                val retry = server.takeRequest()
                assertEquals("/file", retry.path)
                assertNull(retry.getHeader("Range"))
                assertNull(retry.getHeader("If-Range"))
            }
        }
    }

    @Test fun repeated416AfterRedirectIsTerminalAndPreservesPrefix(): Unit = runBlocking {
        MockWebServer().use { server ->
            val dir = temporary.newFolder()
            val item = downloadItem(server.url("/start").toString())
            val partial = File(dir, "${item.fileName}.part").apply { writeText("old") }
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/file"))
            repeat(2) { server.enqueue(MockResponse().setResponseCode(416)) }
            val failure = assertFailsWith<DownloadHttpException> { get(item, dir, "\"one\"") }
            assertFalse(shouldRetryAndroidDownload(failure, 0))
            assertEquals(3, server.requestCount)
            assertEquals("old", partial.readText())
            assertEquals("/start", server.takeRequest().path)
            assertEquals("/file", server.takeRequest().path)
            assertNull(server.takeRequest().getHeader("Range"))
        }
    }

    @Test fun deferredTargetDoesNotRequeryResolverAfterRecreation(): Unit = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        MockWebServer().use { source ->
            MockWebServer().use { target ->
                val url = target.url("/clip").newBuilder().host("127.0.0.1").build()
                repeat(2) { source.enqueue(MockResponse().setResponseCode(302).addHeader("Location", url)) }
                target.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "120"))
                val item = downloadItem(source.url("/link").toString())
                val scheduler = AndroidDownloadScheduler(context)
                assertTrue(scheduler.execute(scheduler.store.begin(item)) {})
                val next = AndroidDownloadScheduler(context)
                val pending = assertNotNull(next.store.get(item.fileName))
                assertEquals(DownloadStage.ServerWait, pending.item.stage)
                assertTrue(next.execute(pending) {})
                assertEquals(1, next.store.get(item.fileName)?.retryCount)
                assertEquals(1, source.requestCount)
                assertEquals(1, target.requestCount)
            }
        }
    }
}
