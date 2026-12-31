package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.PlayerSettingsUiState
import com.nuvio.app.features.player.launchPlayerNextEpisodeAutoPlay
import com.nuvio.app.features.player.savedEpisodesFor
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import com.nuvio.app.features.streams.StreamItem
import java.io.File
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36])
class DownloadSourceSwitchTest {
    private val repo = DownloadsRepository
    private lateinit var scheduler: AndroidDownloadScheduler
    private val failed = downloadItem("https://example.invalid/media?key=old").copy(
        status = DownloadStatus.Failed, providerAddonId = "original", sourceHeaders = emptyMap(),
        errorMessage = "HTTP 302", seasonNumber = 2, episodeNumber = 1, contentType = "series",
        httpConsent = false,
    )

    @Before fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        DownloadsStorage.initialize(context)
        scheduler = DownloadsPlatformDownloader.scheduler(context)
    }

    @After fun clear() = repo.clearLocalState()

    private fun restore(vararg items: DownloadItem) {
        repo.clearLocalState()
        DownloadsStorage.savePayload(Json.encodeToString(mapOf("items" to items.toList())))
        repo.ensureLoaded()
    }

    private fun enqueue(stream: StreamItem, pendingId: String? = null, episode: Int = 1) = repo.enqueueFromStream(
        "series", failed.videoId, failed.parentMetaId, "series", "Test", null, null, null,
        2, episode, null, null, stream, httpConsent = true, offlineLanguage = "", replace = true,
        replacePendingId = pendingId,
    )

    @Test fun localNextEpisodeChecksIdentityAndNeverFallsThroughToAddonSearch(): Unit = runBlocking {
        val dir = scheduler.directory.apply { mkdirs() }
        val season = (1..3).map { n ->
            val file = File(dir, "saved-$n.mp4").apply { writeBytes(testClip()) }
            failed.copy(
                id = "local-$n", videoId = "shared", parentMetaId = "series", parentMetaType = "series",
                fileName = file.name, episodeNumber = n, episodeTitle = "Part $n", status = DownloadStatus.Completed,
                errorMessage = null, localFileUri = file.toURI().toString(),
            ).withoutCredentials()
        }
        restore(*season.toTypedArray())
        val local = repo.uiState.value.items.savedEpisodesFor("series")
        assertEquals(3, local.size)
        val events = mutableListOf<String>()
        repeat(2) {
            val job = launchPlayerNextEpisodeAutoPlay(
                previousJob = null,
                nextEpisodeInfo = NextEpisodeInfo("shared", 2, 2, "Part 2", null, null, null, true, false, null),
                allEpisodes = local,
                onMissingLocalEpisode = { events.add("missing") },
                parentMetaId = "series", parentMetaType = "series", contentType = "series",
                settings = PlayerSettingsUiState(), currentStreamBingeGroup = null,
                currentAddonId = null, currentAddonName = null,
                onDownloadedEpisodeSelected = { item, video ->
                    assertEquals(2, video.episode)
                    events.add(item.id)
                },
                onEpisodeStreamSelected = { _, _, _ -> fail("Unexpected stream") },
                onManualSelectionRequired = { fail("Unexpected picker") },
                onSearchingChanged = { fail("Unexpected search") },
                onSourceNameChanged = {}, onCountdownChanged = {}, onNextEpisodeCardVisibleChanged = {},
            )
            assertNull(job)
            if (it == 0) assertTrue(File(dir, "saved-2.mp4").delete())
        }
        assertEquals(listOf("local-2", "missing"), events)
        assertTrue(File(dir, "saved-1.mp4").exists() && File(dir, "saved-3.mp4").exists())
    }

    @Test fun failureCanSwitchSourceWithoutAppendingOldBytesOrLosingSavedVideo(): Unit = runBlocking {
        val dir = scheduler.directory.apply { mkdirs() }
        val old = File(dir, "saved.mp4").apply { writeBytes(testClip()) }
        val saved = failed.copy(id = "saved", fileName = old.name, status = DownloadStatus.Completed,
            errorMessage = null, localFileUri = old.toURI().toString()).withoutCredentials()
        restore(failed.copy(replacesId = saved.id), saved)
        File(dir, "${failed.fileName}.part").writeText("old incomplete file")
        MockWebServer().use { server ->
            server.enqueue(videoResponse())
            val stream = StreamItem(url = server.url("/fresh").toString(), addonId = "new", addonName = "test")
            assertEquals(DownloadEnqueueResult.AlreadyQueued, enqueue(stream))
            assertEquals(DownloadEnqueueResult.AlreadyQueued, enqueue(stream, "obsolete"))
            assertEquals(DownloadEnqueueResult.Replaced, enqueue(stream, failed.id))
            assertEquals(DownloadEnqueueResult.AlreadyQueued, enqueue(stream, failed.id))
            val selected = repo.uiState.value.activeItems.single()
            assertEquals(saved.id, selected.replacesId)
            assertEquals(0L, selected.downloadedBytes)
            assertNull(selected.errorMessage)
            assertNotEquals(failed.fileName, selected.fileName)
            assertEquals(stream.url, selected.sourceUrl)
            assertEquals(stream.addonId, selected.providerAddonId)
            assertTrue(old.isFile)
            val transfer = assertNotNull(scheduler.store.get(selected.fileName))
            assertFalse(scheduler.execute(transfer) {})
            assertEquals(DownloadStatus.Completed, scheduler.store.get(selected.fileName)?.item?.status)
            assertEquals(1, server.requestCount)
            val received = server.takeRequest()
            assertEquals("/fresh", received.path)
            assertNull(received.getHeader("Range"))
            assertNull(received.getHeader("Authorization"))
        }
    }

    @Test fun differentEpisodeIsIndependentAndRefreshedLinkIsNotAnOldRetry() {
        restore(failed)
        val original = StreamItem(url = failed.sourceUrl, addonId = "original", addonName = "original")
        val refreshed = original.copy(url = "https://example.invalid/media?key=new")
        assertTrue(failed.usesSource(original))
        assertFalse(failed.usesSource(refreshed))
        assertEquals(DownloadEnqueueResult.AlreadyQueued, enqueue(original, failed.id))
        assertEquals(DownloadEnqueueResult.Started, enqueue(refreshed, episode = 2))
        assertEquals(DownloadEnqueueResult.Replaced, enqueue(refreshed, failed.id))
        val active = repo.uiState.value.activeItems
        assertEquals(setOf(1, 2), active.map { it.episodeNumber }.toSet())
        assertTrue(active.all { it.sourceUrl == refreshed.url })
        val first = active.single { it.episodeNumber == 1 }
        assertEquals(DownloadEnqueueResult.AlreadyQueued, enqueue(original, first.id))
        repo.pauseDownload(first.id)
        assertEquals(DownloadEnqueueResult.Replaced, enqueue(original, first.id))
    }

    @Test fun ordinaryRetryAndBlockNeverGrantConsent() {
        val mode = PlaybackHttpPolicy.state.value.mode
        try {
            restore(failed.copy(stage = DownloadStage.HttpRedirect))
            repo.retryDownload(failed.id)
            assertNull(scheduler.store.get(failed.fileName))
            PlaybackHttpPolicy.initialize("Block") { true }
            repo.resumeDownload(failed.id, approveRedirect = true)
            assertNull(scheduler.store.get(failed.fileName))
            PlaybackHttpPolicy.initialize(PlaybackHttpMode.Ask.name) { true }
            repo.resumeDownload(failed.id, approveRedirect = true)
            val resumed = assertNotNull(scheduler.store.get(failed.fileName))
            assertTrue(resumed.item.httpConsent)
            assertEquals(DownloadStage.Queued, resumed.item.stage)
        } finally {
            PlaybackHttpPolicy.initialize(mode.name) { true }
        }
    }
}
