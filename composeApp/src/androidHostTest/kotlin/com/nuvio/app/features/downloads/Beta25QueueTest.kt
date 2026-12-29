package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamItem
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Beta25QueueTest {
    @Test fun replacementIsTransactionalAcrossRestartAndRepeatedTaps() {
        val context = RuntimeEnvironment.getApplication()
        DownloadsStorage.initialize(context)
        val scheduler = DownloadsPlatformDownloader.scheduler(context)
        val repo = DownloadsRepository
        val old = File(scheduler.directory.apply { mkdirs() }, "first.mp4").apply { writeBytes(testClip()) }
        val saved = downloadItem(id = "old").copy(status = DownloadStatus.Completed,
            fileName = old.name, localFileUri = old.toURI().toString()).withoutCredentials()
        fun restore(vararg items: DownloadItem) {
            repo.clearLocalState()
            DownloadsStorage.savePayload(Json.encodeToString(mapOf("items" to items.toList())))
            repo.ensureLoaded()
        }
        fun request() = repo.enqueueFromStream(
            "movie", saved.videoId, saved.parentMetaId, "movie", "Test", null, null, null,
            null, null, null, null, StreamItem(url = "https://example.org/new.mp4", addonId = "embedded", addonName = "test"),
            offlineLanguage = "", replace = true,
        )
        try {
            restore(saved)
            assertEquals(DownloadEnqueueResult.Replaced, request())
            assertEquals(DownloadEnqueueResult.AlreadyQueued, request())
            assertEquals(2, repo.uiState.value.items.size)
            assertTrue(old.isFile)
            val queued = repo.uiState.value.activeItems.single()
            assertEquals(saved.id, queued.replacesId)
            repo.cancelDownload(queued.id)
            assertTrue(old.isFile)
            assertEquals(saved.id, repo.findPlayableDownloadByVideoId(saved.videoId)?.id)
            val replacement = File(scheduler.directory, "replacement.mkv").apply { writeBytes(testClip("mkv")) }
            val verified = saved.copy(id = "new", fileName = replacement.name, replacesId = saved.id,
                localFileUri = replacement.toURI().toString())
            restore(verified, saved)
            assertFalse(old.exists())
            assertTrue(replacement.isFile)
            assertEquals("new", repo.uiState.value.items.single().id)
        } finally {
            repo.clearLocalState()
        }
    }

    @Test fun pausedItemWaitingForSlotMakesNoRequest(): Unit = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return videoResponse()
                }
            }
            val first = scheduler.store.begin(downloadItem(server.url("/first").toString()))
            val next = scheduler.store.begin(downloadItem(server.url("/second").toString(), "second").copy(fileName = "two.mp4"))
            val active = async(Dispatchers.Default) { scheduler.execute(first) {} }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val pending = async(Dispatchers.Default) { scheduler.execute(next) {} }
            try {
                assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertNull(server.takeRequest(250, TimeUnit.MILLISECONDS))
                scheduler.pause(next.item.fileName)
            } finally {
                release.countDown()
            }
            assertFalse(active.await())
            assertFalse(pending.await())
            assertEquals(1, server.requestCount)
            assertEquals(DownloadStatus.Paused, scheduler.store.get(next.item.fileName)?.item?.status)
        }
    }
}
