package com.nuvio.app.features.player

import android.app.Application
import androidx.media3.common.Player
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.AddonsUiState
import com.nuvio.app.features.addons.ManagedAddon
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import android.content.Context
import androidx.compose.ui.Modifier
import com.nuvio.app.features.streams.StreamAutoPlayMode
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.WatchProgressStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerSourceFallbackTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val failedUrl = "https://example.com/failed.mkv"
    private val candidates = (1..5).map { index ->
        StreamItem(name = "Source $index", url = "https://example.com/source-$index.mkv", addonName = "Test", addonId = "test")
    }

    @Before
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        listOf("nuvio_watch_progress", "nuvio_player_settings").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        PlayerSettingsStorage.initialize(context)
        WatchProgressStorage.initialize(context)
        WatchProgressRepository.clearLocalState()
    }

    @After
    fun cleanup() {
        scope.cancel()
        WatchProgressRepository.clearLocalState()
    }

    @Test
    fun liveReplacementUsesOnlyThePlayingAddonAndRejectsAnotherClipDuringCooldown() = runBlocking {
        MockWebServer().use { addon ->
            val url = addon.url("/manifest.json").toString()
            val id = "addon:local:$url"
            val manifest = AddonManifest(
                "local", "Test", "Fixture", "1", resources = listOf(AddonResource("stream", listOf("movie"))),
                types = listOf("movie"), transportUrl = url,
            )
            val fresh = addon.url("/new.m3u8").toString()
            addon.enqueue(MockResponse().setBody("""{"streams":[{"name":"Failed","url":"$fresh"}]}"""))
            val player = mockk<Player>(relaxed = true)
            var live = true
            var ended = false
            every { player.isCurrentMediaItemLive } answers { live }
            every { player.isCurrentMediaItemDynamic } answers { live }
            every { player.isPlaying } answers { !ended }
            every { player.playbackState } answers { if (ended) Player.STATE_ENDED else Player.STATE_READY }
            every { player.duration } answers { if (live) 120_000L else 20_000L }
            every { player.currentPosition } answers { if (live) 78_000L else 20_000L }
            val runtime = runtime().apply {
                activeProviderAddonId = id
                activeStream = activeStream?.copy(addonId = id)
                playerSettingsUiState = playerSettingsUiState.copy(streamReuseLastLinkEnabled = false)
            }
            val original = runtime.activePlaybackKey
            val vod = VodPlaybackContinuity()
            fun interrupt(): Boolean {
                val recovery = Media3LiveRecovery()
                live = true
                ended = false
                recovery.observe(player)
                live = false
                val raw = PlayerPlaybackSnapshot(isPlaying = true, positionMs = 19_000L, durationMs = 20_000L)
                val substitute = recovery.snapshot(player, raw, vod)
                assertEquals(78_000L, substitute.positionMs)
                assertFalse(substitute.sourceInterrupted)
                ended = true
                val end = recovery.snapshot(player, raw.copy(isEnded = true, isPlaying = false), vod)
                assertTrue(end.liveInterrupted)
                assertFalse(end.isEnded)
                assertTrue(runtime.updatePlaybackSnapshot(end))
                return runtime.tryRefreshExpiredLinkAfterError("interrupted", interruptedContent = true)
            }
            mockkObject(AddonRepository)
            try {
                every { AddonRepository.uiState } returns MutableStateFlow(AddonsUiState(listOf(ManagedAddon(url, manifest))))
                assertTrue(interrupt())
                withTimeout(10_000) { runtime.credentialRefreshJob!!.join() }
                assertEquals(1, addon.requestCount)
                assertEquals("/stream/movie/tt2026.json", addon.takeRequest().path)
                assertEquals(fresh, runtime.activeSourceUrl)
                assertFalse(runtime.updatePlaybackSnapshot(PlayerPlaybackSnapshot(isEnded = true), original))
                assertTrue(runtime.updatePlaybackSnapshot(PlayerPlaybackSnapshot(isLive = true, isPlaying = true)))
                assertFalse(interrupt())
                assertEquals(1, addon.requestCount)
            } finally {
                unmockkObject(AddonRepository)
            }
        }
    }

    @Test
    fun manifestRenewalRetainsPauseAndIgnoresADelayedResponseAfterChannelChange() = runBlocking {
        MockWebServer().use { addon ->
            val url = addon.url("/manifest.json").toString()
            val id = "addon:local:$url"
            val manifest = AddonManifest(
                "local", "Test", "Fixture", "1", resources = listOf(AddonResource("stream", listOf("movie"))),
                types = listOf("movie"), transportUrl = url,
            )
            mockkObject(AddonRepository)
            try {
                every { AddonRepository.uiState } returns MutableStateFlow(AddonsUiState(listOf(ManagedAddon(url, manifest))))
                for (changed in listOf(false, true)) {
                    val fresh = addon.url("/new-$changed.m3u8").toString()
                    addon.enqueue(MockResponse().setBody("""{"streams":[{"name":"Failed","url":"$fresh"}]}""")
                        .setBodyDelay(400, java.util.concurrent.TimeUnit.MILLISECONDS))
                    val runtime = runtime().apply {
                        activeProviderAddonId = id
                        shouldPlay = false
                        activeStream = activeStream?.copy(addonId = id)
                        playerSettingsUiState = playerSettingsUiState.copy(streamReuseLastLinkEnabled = false)
                    }
                    val session = LiveManifestSession()
                    session.next()
                    session.next()
                    assertTrue(runtime.tryRefreshExpiredLinkAfterError("live", true, session))
                    assertTrue(runtime.tryRefreshExpiredLinkAfterError("live", true, session))
                    if (changed) runtime.sourceRevision++
                    withTimeout(10_000) { runtime.credentialRefreshJob!!.join() }
                    assertEquals(if (changed) failedUrl else fresh, runtime.activeSourceUrl)
                    assertEquals(!changed, runtime.renewedManifest?.second === session)
                    assertFalse(runtime.shouldPlay)
                }
                assertEquals(2, addon.requestCount)
            } finally {
                unmockkObject(AddonRepository)
            }
        }
    }

    @Test
    fun nextCandidateIsTheFirstMatchNotTriedYet() {
        val tried = setOfNotNull(candidates[0].playerSourceIdentityKey())

        val next = nextSourceFallbackCandidate(candidates, settings(), tried)

        assertEquals(candidates[1], next)
    }

    @Test
    fun otherCopiesOfTheFailedTorrentAreSkipped() {
        val sameTorrent = StreamItem(name = "Same", url = "https://example.com/same.mkv", infoHash = HASH, addonName = "Test", addonId = "test")
        val other = candidates[0]

        val next = nextSourceFallbackCandidate(listOf(sameTorrent, other), settings(), emptySet(), failedInfoHash = HASH)

        assertEquals(other, next)
    }

    @Test
    fun noCandidateWhenEverySourceWasTried() {
        val tried = candidates.mapNotNull { it.playerSourceIdentityKey() }.toSet()

        assertNull(nextSourceFallbackCandidate(candidates, settings(), tried))
    }

    @Test
    fun regexModeOnlyFallsBackToMatchingSources() {
        val regexSettings = settings().copy(streamAutoPlayMode = StreamAutoPlayMode.REGEX_MATCH, streamAutoPlayRegex = "Source 3")

        assertEquals(candidates[2], nextSourceFallbackCandidate(candidates, regexSettings, emptySet()))
    }

    @Test
    fun replacementBeforePlaybackStartedKeepsTheResumePosition() {
        val runtime = runtime(initialPositionMs = 120_000L)

        runtime.playReplacementSource(candidates[0], candidates[0].url!!, "tt2026")

        assertEquals(candidates[0].url, runtime.activeSourceUrl)
        assertEquals(120_000L, runtime.activeInitialPositionMs)
        assertEquals(candidates[0].url, runtime.autoSelectedSourceUrl)
    }

    @Test
    fun noFallbackAfterTheConfiguredNumberOfSources() {
        val runtime = runtime()
        runtime.playerSettingsUiState = runtime.playerSettingsUiState.copy(streamAutoPlayFallbackMaxSources = 2)
        runtime.sourceFallbackAttempts = 2

        assertFalse(runtime.tryFallbackToNextSourceAfterError("failed"))
    }

    @Test
    fun sourcePickedByTheUserNeverFallsBack() {
        assertFalse(runtime(autoSelected = false).tryFallbackToNextSourceAfterError("failed"))
    }

    @Test
    fun engineSwitchOnErrorExcludesTheFallback() {
        val runtime = runtime()
        runtime.playerSettingsUiState = runtime.playerSettingsUiState.copy(autoSwitchPlaybackEngineOnError = true)

        assertFalse(runtime.tryFallbackToNextSourceAfterError("failed"))
    }

    @Test
    fun failureAfterPlaybackStartedNeverFallsBack() {
        val runtime = runtime()
        runtime.initialLoadCompleted = true

        assertFalse(runtime.tryFallbackToNextSourceAfterError("failed"))
    }

    @Test
    fun manualSourceSelectionModeNeverFallsBack() {
        val runtime = runtime()
        runtime.playerSettingsUiState = runtime.playerSettingsUiState.copy(streamAutoPlayMode = StreamAutoPlayMode.MANUAL)

        assertFalse(runtime.tryFallbackToNextSourceAfterError("failed"))
    }

    @Test
    fun theNextEpisodeAutoPlayPickedStartsTheFallbackOver() {
        val runtime = runtime()
        runtime.sourceFallbackAttempts = 2
        runtime.sourceFallbackTriedKeys += "earlier episode"
        val nextUrl = "https://example.com/next-episode.mkv"
        runtime.activeSourceUrl = nextUrl

        runtime.restartSourceFallback(nextUrl, PlayerSourceFallbackTried(keys = setOf("tried while resolving"), attempts = 1))

        assertEquals(nextUrl, runtime.autoSelectedSourceUrl)
        assertEquals(1, runtime.sourceFallbackAttempts)
        assertEquals(setOf("tried while resolving"), runtime.sourceFallbackTriedKeys)
    }

    @Test
    fun anEpisodeTheUserPickedHasNothingToFallBackFrom() {
        val runtime = runtime()
        val pickedUrl = "https://example.com/picked-episode.mkv"
        runtime.activeSourceUrl = pickedUrl

        runtime.restartSourceFallback(pickedUrl, autoSelection = null)

        assertNull(runtime.autoSelectedSourceUrl)
        assertEquals(0, runtime.sourceFallbackAttempts)
        assertFalse(runtime.tryFallbackToNextSourceAfterError("failed"))
    }

    @Test
    fun returningToAnEarlierUrlRejectsItsDelayedSnapshotAndPreservesPause() {
        val player = runtime()
        player.initialLoadCompleted = true
        player.shouldPlay = false
        val first = player.activePlaybackKey
        val paused = PlayerPlaybackSnapshot(positionMs = 14440, durationMs = 90000, isLoading = false)
        player.updatePlaybackSnapshot(paused)
        for (invalid in listOf("https:///bad", "file:///data/private", "content://other/1", "https://bad host/path")) {
            player.playReplacementSource(candidates.first(), invalid, "tt2026")
            assertEquals(first, player.activePlaybackKey)
        }
        for (url in listOf("http://example.com/a.m3u8", "https://example.com/b.mpd",
            "https://example.com/c.mp4", failedUrl, failedUrl)) {
            player.playReplacementSource(candidates.first().copy(url = url), url, "tt2026")
            assertEquals(url, player.activeSourceUrl)
            assertFalse(player.shouldPlay)
            assertEquals(14440L, player.activeInitialPositionMs)
            assertFalse(player.updatePlaybackSnapshot(PlayerPlaybackSnapshot(positionMs = 0), first))
            assertTrue(player.updatePlaybackSnapshot(paused))
        }
        assertTrue(validReplacementTarget("rtsp://user:pass@media.example:8554/track"))
    }

    private fun settings() = PlayerSettingsUiState(
        streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM,
        streamAutoPlayFallbackOnFailure = true,
        autoSwitchPlaybackEngineOnError = false,
        streamReuseLastLinkEnabled = false,
    )

    private fun nextSourceFallbackCandidate(
        streams: List<StreamItem>,
        settings: PlayerSettingsUiState,
        triedKeys: Set<String>,
        failedInfoHash: String? = null,
    ) = nextSourceFallbackCandidate(
        streams = streams,
        settings = settings,
        triedKeys = triedKeys,
        failedAddonId = "test",
        failedInfoHash = failedInfoHash,
        installedAddonNames = setOf("Test"),
        debridEnabled = false,
        activeResolverProviderId = null,
    )

    private fun runtime(autoSelected: Boolean = true, initialPositionMs: Long = 0L) = PlayerScreenRuntime(
        PlayerScreenArgs(
            profileId = 1,
            title = "Movie",
            sourceUrl = failedUrl,
            sourceAudioUrl = null,
            sourceHeaders = emptyMap(),
            sourceResponseHeaders = emptyMap(),
            streamType = null,
            providerName = "Test",
            streamTitle = "Failed",
            streamSubtitle = null,
            initialBingeGroup = null,
            pauseDescription = null,
            onBack = {},
            onOpenInExternalPlayer = null,
            onOpenExternalUrl = null,
            modifier = Modifier,
            logo = null,
            poster = null,
            background = null,
            seasonNumber = null,
            episodeNumber = null,
            episodeTitle = null,
            episodeThumbnail = null,
            contentType = "movie",
            videoId = "tt2026",
            parentMetaId = "tt2026",
            parentMetaType = "movie",
            providerAddonId = "test",
            torrentInfoHash = null,
            torrentFileIdx = null,
            torrentFilename = null,
            torrentTrackers = emptyList(),
            initialPositionMs = initialPositionMs,
            initialProgressFraction = null,
            stream = StreamItem(name = "Failed", url = failedUrl, addonName = "Test", addonId = "test"),
            sourceAutoSelected = autoSelected,
        ),
    ).apply {
        scope = this@PlayerSourceFallbackTest.scope
        playerSettingsUiState = settings()
    }

    private companion object {
        const val HASH = "0123456789abcdef0123456789abcdef01234567"
    }
}
