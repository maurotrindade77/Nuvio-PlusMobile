package com.nuvio.app.features.downloads

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34, 36])
class DownloadRecoveryTest {
    private val media = testClip() + ByteArray(2_500_000) { (it % 251).toByte() }
    private fun interrupted() = MockResponse().setHeader("ETag", "\"stable\"")
        .setBody(Buffer().write(media)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)

    @Test fun midstreamLossRecoversAtFinalUrlWithoutResolvingAgain(): Unit = runBlocking {
        MockWebServer().use { source ->
            MockWebServer().use { server ->
                source.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/movie")))
                server.enqueue(interrupted())
                val from = media.size / 2
                server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"stable\"")
                    .setHeader("Content-Range", "bytes $from-${media.lastIndex}/${media.size}")
                    .setBody(Buffer().write(media, from, media.size - from)))
                val item = downloadItem(source.url("/link").toString())
                val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
                assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
                val saved = assertNotNull(scheduler.store.get(item.fileName))
                assertEquals(DownloadStatus.Completed, saved.item.status)
                assertEquals(1, source.requestCount)
                assertEquals(2, server.requestCount)
                assertNull(server.takeRequest().getHeader("Authorization"))
                val resumed = server.takeRequest()
                assertEquals("bytes=$from-", resumed.getHeader("Range"))
                assertEquals("\"stable\"", resumed.getHeader("If-Range"))
                assertNull(resumed.getHeader("Authorization"))
                assertContentEquals(media, File(scheduler.directory, item.fileName).readBytes())
            }
        }
    }

    @Test fun denialAfterDropKeepsRealBytesAndStops(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(interrupted())
            server.enqueue(MockResponse().setResponseCode(403).setBody("private response"))
            val item = downloadItem(server.url("/movie").toString())
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val first = scheduler.store.begin(item)
            if (scheduler.execute(first) {}) {
                assertFalse(scheduler.execute(assertNotNull(scheduler.store.get(item.fileName))) {})
            }
            val record = assertNotNull(scheduler.store.get(item.fileName))
            val partial = File(scheduler.directory, "${item.fileName}.part")
            assertEquals(DownloadStatus.Failed, record.item.status)
            assertTrue(partial.length() > 1_000_000)
            assertEquals(partial.length(), record.item.downloadedBytes)
            assertTrue("403" in record.item.errorMessage.orEmpty())
            assertFalse("private" in record.item.errorMessage.orEmpty())
            assertEquals(2, server.requestCount)
            assertFalse(File(scheduler.directory, item.fileName).exists())
        }
    }

    @Test fun lossWithoutValidatorRestartsWithoutAppending(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(interrupted().removeHeader("ETag"))
            server.enqueue(videoResponse())
            val item = downloadItem(server.url("/movie").toString())
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
            assertEquals(2, server.requestCount)
            repeat(2) {
                val request = server.takeRequest()
                assertNull(request.getHeader("Range"))
                assertNull(request.getHeader("If-Range"))
            }
            assertContentEquals(testClip(), File(scheduler.directory, item.fileName).readBytes())
        }
    }

    @Test fun repeatedLossYieldsToSchedulerAfterOneReconnect(): Unit = runBlocking {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(interrupted().removeHeader("ETag")) }
            server.enqueue(MockResponse().setResponseCode(403))
            val item = downloadItem(server.url("/movie").toString())
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            assertTrue(scheduler.execute(scheduler.store.begin(item)) {})
            val saved = assertNotNull(scheduler.store.get(item.fileName))
            assertEquals(DownloadStage.Retry, saved.item.stage)
            assertEquals(1, saved.retryCount)
            assertEquals(2, server.requestCount)
            assertEquals(media.size / 2L, saved.item.downloadedBytes)
        }
    }

    @Test fun droppedAfterHeadersRetriesWithoutWaitingForAnotherJob(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Length", media.size)
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END))
            server.enqueue(videoResponse())
            val item = downloadItem(server.url("/movie").toString())
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
            assertEquals(2, server.requestCount)
            repeat(2) { assertNull(server.takeRequest().getHeader("Range")) }
            assertContentEquals(testClip(), File(scheduler.directory, item.fileName).readBytes())
        }
    }

    @Test fun changedTotalCannotBeCombinedWithTheOriginalPrefix(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(interrupted())
            val from = media.size / 2
            server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"stable\"")
                .setHeader("Content-Range", "bytes $from-${media.size}/${media.size + 1}")
                .setBody(Buffer().write(media, from, media.size - from).writeByte(1)))
            val item = downloadItem(server.url("/movie").toString())
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
            assertEquals(2, server.requestCount)
            assertEquals(DownloadStatus.Failed, scheduler.store.get(item.fileName)?.item?.status)
            assertFalse(File(scheduler.directory, item.fileName).exists())
        }
    }

    @Test fun initialDenialIsTerminalWithoutRetry(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(videoResponse())
            val item = downloadItem(server.url("/movie").toString())
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
            val saved = assertNotNull(scheduler.store.get(item.fileName))
            assertEquals(DownloadStatus.Failed, saved.item.status)
            assertTrue("403" in saved.item.errorMessage.orEmpty())
            assertEquals(1, server.requestCount)
        }
    }
}
