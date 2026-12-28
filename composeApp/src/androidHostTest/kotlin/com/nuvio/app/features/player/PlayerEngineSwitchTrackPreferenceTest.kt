package com.nuvio.app.features.player

import android.app.Application
import androidx.compose.ui.Modifier
import com.nuvio.app.features.watchprogress.WatchProgressRepository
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Covers the audio/subtitle carry-over that happens when the playback engine switches, either
 * manually or through the automatic failover. Mirrors NuvioTV's engine-switch track preference
 * handling (`rememberCurrentTrackPreferenceForEngineSwitch` /
 * `clearPendingEngineSwitchTrackPreference`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerEngineSwitchTrackPreferenceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Before
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        listOf("nuvio_player_track_preferences", "nuvio_watch_progress").forEach {
            context.getSharedPreferences(it, android.content.Context.MODE_PRIVATE).edit().clear().commit()
        }
        PlayerTrackPreferenceStorage.initialize(context)
        WatchProgressRepository.clearLocalState()
    }

    @After
    fun cleanup() {
        scope.cancel()
        WatchProgressRepository.clearLocalState()
    }

    @Test
    fun switchingEngineRestoresTheAudioTrackOfTheOldEngine() {
        val runtime = runtime()
        runtime.playerController = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en", isSelected = true),
                AudioTrack(index = 1, id = "2", label = "Japanese", language = "ja"),
            ),
        )

        runtime.rememberCurrentTrackPreferenceForEngineSwitch(AndroidPlaybackEngine.Libmpv)

        // libmpv reports numeric ids and a different ordering, so only the language can match.
        val newEngine = FakeController(
            playbackEngine = AndroidPlaybackEngine.Libmpv,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "Japanese", language = "ja"),
                AudioTrack(index = 1, id = "2", label = "English", language = "en"),
            ),
        )
        runtime.playerController = newEngine

        runtime.refreshTracks()

        // The English track now sits at index 1 in the new engine's list.
        assertEquals(listOf(1), newEngine.audioSelections)
        assertEquals(1, runtime.selectedAudioIndex)
        assertNull(runtime.pendingEngineSwitchTrackPreference)
    }

    @Test
    fun switchingEngineKeepsAddonSubtitlesForTheSameSource() {
        val runtime = runtime()
        runtime.resetIdentityStateIfNeeded()
        runtime.resetAddonSubtitlesIfSourceChanged()
        val fetchKey = "movie|tt1234567|opensubtitles"
        runtime.autoFetchedAddonSubtitlesForKey = fetchKey

        runtime.playbackEngineOverride = AndroidPlaybackEngine.Libmpv
        runtime.resetIdentityStateIfNeeded()
        runtime.resetAddonSubtitlesIfSourceChanged()
        assertEquals(fetchKey, runtime.autoFetchedAddonSubtitlesForKey)

        runtime.activeSourceUrl = "file:///other.mp4"
        runtime.resetIdentityStateIfNeeded()
        runtime.resetAddonSubtitlesIfSourceChanged()
        assertNull(runtime.autoFetchedAddonSubtitlesForKey)
    }

    @Test
    fun switchingEngineRestoresTheSubtitleTrackOfTheOldEngine() {
        val runtime = runtime()
        runtime.playerController = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedSubtitleTracks = listOf(
                SubtitleTrack(index = 0, id = "1", label = "English", language = "en"),
                SubtitleTrack(index = 1, id = "2", label = "French", language = "fr", isSelected = true),
            ),
        )

        runtime.rememberCurrentTrackPreferenceForEngineSwitch(AndroidPlaybackEngine.Libmpv)

        val newEngine = FakeController(
            playbackEngine = AndroidPlaybackEngine.Libmpv,
            exposedSubtitleTracks = listOf(
                SubtitleTrack(index = 0, id = "1", label = "French", language = "fr"),
                SubtitleTrack(index = 1, id = "2", label = "English", language = "en"),
            ),
        )
        runtime.playerController = newEngine

        runtime.refreshTracks()

        assertEquals(listOf(0), newEngine.subtitleSelections)
        assertEquals(0, runtime.selectedSubtitleIndex)
        assertNull(runtime.pendingEngineSwitchTrackPreference)
    }

    @Test
    fun switchingEngineKeepsSubtitlesDisabledWhenTheyWereTurnedOff() {
        val runtime = runtime()
        runtime.playerController = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedSubtitleTracks = listOf(
                SubtitleTrack(index = 0, id = "1", label = "English", language = "en"),
            ),
        )
        runtime.isUserExplicitSubtitleSelection = true
        runtime.selectedSubtitleIndex = -1

        runtime.rememberCurrentTrackPreferenceForEngineSwitch(AndroidPlaybackEngine.Libmpv)

        val newEngine = FakeController(
            playbackEngine = AndroidPlaybackEngine.Libmpv,
            exposedSubtitleTracks = listOf(
                SubtitleTrack(index = 0, id = "1", label = "English", language = "en"),
            ),
        )
        runtime.playerController = newEngine

        runtime.refreshTracks()

        assertEquals(listOf(-1), newEngine.subtitleSelections)
        assertEquals(-1, runtime.selectedSubtitleIndex)
        assertTrue(runtime.isUserExplicitSubtitleSelection)
        assertNull(runtime.pendingEngineSwitchTrackPreference)
    }

    @Test
    fun carryOverIsNotAppliedToTheEngineItWasCapturedOn() {
        val runtime = runtime()
        val oldEngine = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en", isSelected = true),
            ),
        )
        runtime.playerController = oldEngine

        runtime.rememberCurrentTrackPreferenceForEngineSwitch(AndroidPlaybackEngine.Libmpv)

        runtime.refreshTracks()

        // The old engine is still the one attached: nothing is selected explicitly.
        assertEquals(emptyList(), oldEngine.audioSelections)
        assertNotNull(runtime.pendingEngineSwitchTrackPreference)
    }

    @Test
    fun carryOverIsDroppedWhenTheSourceChanges() {
        val runtime = runtime()
        runtime.playerController = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en", isSelected = true),
            ),
        )

        runtime.rememberCurrentTrackPreferenceForEngineSwitch(AndroidPlaybackEngine.Libmpv)

        runtime.activeSourceUrl = "file:///other.mp4"
        val newEngine = FakeController(
            playbackEngine = AndroidPlaybackEngine.Libmpv,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en"),
            ),
        )
        runtime.playerController = newEngine

        runtime.refreshTracks()

        assertEquals(emptyList(), newEngine.audioSelections)
        assertNull(runtime.pendingEngineSwitchTrackPreference)
    }

    @Test
    fun carryOverKeepsWaitingUntilTheNewEngineExposesItsTracks() {
        val runtime = runtime()
        runtime.playerController = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en", isSelected = true),
            ),
        )

        runtime.rememberCurrentTrackPreferenceForEngineSwitch(AndroidPlaybackEngine.Libmpv)

        val newEngine = FakeController(playbackEngine = AndroidPlaybackEngine.Libmpv)
        runtime.playerController = newEngine

        runtime.refreshTracks()

        assertEquals(emptyList(), newEngine.audioSelections)
        assertNotNull(runtime.pendingEngineSwitchTrackPreference)

        newEngine.exposedAudioTracks = listOf(
            AudioTrack(index = 0, id = "1", label = "English", language = "en"),
        )
        runtime.refreshTracks()

        assertEquals(listOf(0), newEngine.audioSelections)
        assertNull(runtime.pendingEngineSwitchTrackPreference)
    }

    @Test
    fun carryOverIsDroppedWhenAnotherEngineTakesOver() {
        val runtime = runtime()
        runtime.playerController = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en", isSelected = true),
            ),
        )

        runtime.rememberCurrentTrackPreferenceForEngineSwitch(AndroidPlaybackEngine.Libmpv)

        val otherEngine = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en"),
            ),
        )
        runtime.playerController = otherEngine

        runtime.refreshTracks()

        assertEquals(emptyList(), otherEngine.audioSelections)
        assertNull(runtime.pendingEngineSwitchTrackPreference)
    }

    @Test
    fun explicitClearDropsThePendingCarryOver() {
        val runtime = runtime()
        runtime.playerController = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en", isSelected = true),
            ),
        )

        runtime.rememberCurrentTrackPreferenceForEngineSwitch(AndroidPlaybackEngine.Libmpv)
        assertNotNull(runtime.pendingEngineSwitchTrackPreference)

        runtime.clearPendingEngineSwitchTrackPreference()

        assertNull(runtime.pendingEngineSwitchTrackPreference)
    }

    @Test
    fun manualEngineSwitchCapturesTheCurrentSelection() {
        val runtime = runtime()
        runtime.playerController = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en"),
                AudioTrack(index = 1, id = "2", label = "Japanese", language = "ja", isSelected = true),
            ),
        )

        runtime.switchPlaybackEngine()

        assertEquals(AndroidPlaybackEngine.Libmpv, runtime.playbackEngineOverride)
        val pending = runtime.pendingEngineSwitchTrackPreference
        assertEquals("ja", pending?.preference?.audioLanguage)
        assertEquals(AndroidPlaybackEngine.Libmpv, pending?.targetEngine)
    }

    @Test
    fun autoFailoverCapturesTheCurrentSelection() {
        val runtime = runtime()
        runtime.playerController = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en"),
                AudioTrack(index = 1, id = "2", label = "Japanese", language = "ja", isSelected = true),
            ),
        )
        runtime.playerSettingsUiState = runtime.playerSettingsUiState.copy(
            autoSwitchPlaybackEngineOnError = true,
        )

        val failedOver = runtime.maybeFailoverPlaybackEngine(formatFailure = true)

        assertTrue(failedOver)
        assertEquals(AndroidPlaybackEngine.Libmpv, runtime.playbackEngineOverride)
        val pending = runtime.pendingEngineSwitchTrackPreference
        assertEquals("ja", pending?.preference?.audioLanguage)
        assertEquals(AndroidPlaybackEngine.Libmpv, pending?.targetEngine)
    }

    @Test
    fun autoFailoverRunsAtMostOnceForTheSameSource() {
        val runtime = failoverRuntime()
        runtime.resetIdentityStateIfNeeded()

        val first = runtime.maybeFailoverPlaybackEngine(formatFailure = true)
        val second = runtime.maybeFailoverPlaybackEngine(formatFailure = true)

        assertTrue(first)
        assertFalse(second)
        assertEquals(AndroidPlaybackEngine.Libmpv, runtime.playbackEngineOverride)
        assertTrue(runtime.engineFailoverTriggered)
    }

    @Test
    fun engineSwitchDoesNotResetFailoverLockForTheSameSource() {
        val runtime = failoverRuntime()
        runtime.resetIdentityStateIfNeeded()

        assertTrue(runtime.maybeFailoverPlaybackEngine(formatFailure = true))
        runtime.resetIdentityStateIfNeeded()

        assertEquals(AndroidPlaybackEngine.Libmpv, runtime.playbackEngineOverride)
        assertTrue(runtime.engineFailoverTriggered)
        assertFalse(runtime.maybeFailoverPlaybackEngine(formatFailure = true))
    }

    @Test
    fun sourceChangeClearsFailoverLock() {
        val runtime = failoverRuntime()
        runtime.resetIdentityStateIfNeeded()
        assertTrue(runtime.maybeFailoverPlaybackEngine(formatFailure = true))

        runtime.activeSourceUrl = "file:///other.mp4"
        runtime.resetIdentityStateIfNeeded()

        assertNull(runtime.playbackEngineOverride)
        assertFalse(runtime.engineFailoverTriggered)
        assertTrue(runtime.maybeFailoverPlaybackEngine(formatFailure = true))
        assertEquals(AndroidPlaybackEngine.Libmpv, runtime.playbackEngineOverride)
    }

    @Test
    fun manualEngineSwitchAppliesTheCarriedOverSelection() {
        val runtime = runtime()
        runtime.playerController = FakeController(
            playbackEngine = AndroidPlaybackEngine.ExoPlayer,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en", isSelected = true),
            ),
        )

        runtime.switchPlaybackEngine()

        val newEngine = FakeController(
            playbackEngine = AndroidPlaybackEngine.Libmpv,
            exposedAudioTracks = listOf(
                AudioTrack(index = 0, id = "1", label = "English", language = "en"),
            ),
        )
        runtime.playerController = newEngine
        runtime.refreshTracks()

        assertEquals(listOf(0), newEngine.audioSelections)
        assertEquals(0, runtime.selectedAudioIndex)
        assertNull(runtime.pendingEngineSwitchTrackPreference)
    }

    @Test
    fun disabledAlsoAppliesToAutoFormatFailures() {
        val runtime = failoverRuntime()
        runtime.activeSourceUrl = "file:///movie.mkv"
        runtime.playerSettingsUiState = runtime.playerSettingsUiState.copy(autoSwitchPlaybackEngineOnError = false)
        assertFalse(runtime.maybeFailoverPlaybackEngine(formatFailure = true))
    }

    @Test
    fun fixedPlayersRecoverOnceWithoutLosingPauseOrSeek() {
        for (engine in listOf(AndroidPlaybackEngine.ExoPlayer, AndroidPlaybackEngine.Libmpv)) {
            val runtime = failoverRuntime()
            runtime.playerSettingsUiState = runtime.playerSettingsUiState.copy(androidPlaybackEngine = engine)
            runtime.playerController = FakeController(engine)
            runtime.resetIdentityStateIfNeeded()
            runtime.shouldPlay = false
            runtime.pendingSeekTarget = 247000L to kotlin.time.TimeSource.Monotonic.markNow()
            assertFalse(runtime.maybeFailoverPlaybackEngine(formatFailure = false))
            assertTrue(runtime.maybeFailoverPlaybackEngine(formatFailure = true))
            runtime.resetIdentityStateIfNeeded()
            assertEquals(engine.switchTarget, runtime.playbackEngineOverride)
            assertEquals(247000L, runtime.activeInitialPositionMs)
            assertFalse(runtime.shouldPlay)
            assertFalse(runtime.maybeFailoverPlaybackEngine(formatFailure = true))
        }
    }

    @Test
    fun decoderFailureBeforeFirstFrameKeepsPercentResumeForMpv() {
        val runtime = failoverRuntime()
        runtime.resetIdentityStateIfNeeded()
        runtime.activeInitialPositionMs = 0L
        runtime.activeInitialProgressFraction = 0.375f
        runtime.initialSeekApplied = true
        runtime.playbackSnapshot = PlayerPlaybackSnapshot(positionMs = 190L, renderedFrames = 0)
        assertTrue(runtime.maybeFailoverPlaybackEngine(true))
        assertEquals(0L, runtime.activeInitialPositionMs)
        assertEquals(0.375f, runtime.activeInitialProgressFraction)
    }

    @Test
    fun acknowledgedStartWithoutAFrameCannotReplaceSavedProgressOnDecoderFailure() {
        for (frames in listOf(-1, 0, 12)) {
            val runtime = failoverRuntime()
            runtime.resetIdentityStateIfNeeded()
            runtime.activeInitialPositionMs = 247000L
            runtime.initialSeekApplied = true
            runtime.playbackSnapshot = PlayerPlaybackSnapshot(positionMs = 190L, renderedFrames = frames)
            assertTrue(runtime.maybeFailoverPlaybackEngine(true))
            assertEquals(if (frames > 0) 190L else 247000L, runtime.activeInitialPositionMs)
        }
    }

    @Test
    fun remoteSwitchPreservesSourceAndPrivateRequestContext() {
        for (url in listOf("https://example.com/video.mp4", "http://media.example/signed?sig=example")) {
            val runtime = failoverRuntime()
            runtime.activeSourceUrl = url
            runtime.activeSourceHeaders = mapOf("Authorization" to "fixture")
            runtime.activeSourceResponseHeaders = mapOf("Content-Type" to "video/mp4")
            runtime.activeSourceAudioUrl = "https://cdn.example/audio"
            assertTrue(runtime.maybeFailoverPlaybackEngine(true))
            assertEquals(AndroidPlaybackEngine.Libmpv, runtime.playbackEngineOverride)
            assertEquals(url, runtime.activeSourceUrl)
            assertEquals("fixture", runtime.activeSourceHeaders["Authorization"])
        }
    }

    @Test
    fun unownedLoopbackCannotBypassTransportPolicy() {
        for (url in listOf("http://localhost/media", "http://127.0.0.1:1234/media", "content://media/1")) {
            val runtime = failoverRuntime()
            runtime.activeSourceUrl = url
            assertFalse(runtime.maybeFailoverPlaybackEngine(formatFailure = true))
        }
    }

    @Test fun permissionAndConfirmedEngineAreRequiredForDocumentPlayback() {
        val runtime = failoverRuntime()
        runtime.activeSourceUrl = "content://media/1"
        assertEquals(TransferBlock.Permission, runtime.engineTransfer().block)
        runtime.playerController = FakeController(AndroidPlaybackEngine.ExoPlayer, grant = true)
        assertEquals(EngineRoute.Descriptor, runtime.engineTransfer().route)
        assertTrue(runtime.maybeFailoverPlaybackEngine(true))
    }

    @Test fun nativeRemoteFailureReturnsToMedia3AndManualChoiceStillWorks() {
        val runtime = failoverRuntime()
        runtime.activeSourceUrl = "https://media.example/test"
        runtime.playerController = FakeController(AndroidPlaybackEngine.Libmpv)
        assertTrue(runtime.maybeFailoverPlaybackEngine(true))
        assertEquals(AndroidPlaybackEngine.ExoPlayer, runtime.playbackEngineOverride)
        runtime.playerController = FakeController(AndroidPlaybackEngine.ExoPlayer)
        assertFalse(runtime.maybeFailoverPlaybackEngine(true))
        runtime.switchPlaybackEngine()
        assertEquals(AndroidPlaybackEngine.Libmpv, runtime.playbackEngineOverride)
        runtime.activeSourceUrl = "https://media.example/live.m3u8"
        assertEquals(EngineRoute.ScopedHttp, runtime.engineTransfer().route)
        runtime.activeSourceUrl = "file:///offline/playlist.m3u8"
        assertEquals(TransferBlock.Manifest, runtime.engineTransfer().block)
    }

    @Test
    fun userChoiceDisarmsReverseSwitch() {
        val runtime = failoverRuntime()
        runtime.switchPlaybackEngine()
        runtime.playerController = FakeController(AndroidPlaybackEngine.Libmpv)
        assertFalse(runtime.maybeFailoverPlaybackEngine(formatFailure = true))
    }

    @Test
    fun torrentNeedsBothOwnerAndMatchingRouteAndRetainsHdrPriority() {
        val runtime = failoverRuntime()
        val url = "http://127.0.0.1:3456/stream/item"
        runtime.activeTorrentInfoHash = "fixture"
        runtime.activeTorrentFileIdx = 3
        runtime.p2pResolvedSourceUrl = url
        runtime.p2pStreamingState = com.nuvio.app.features.p2p.P2pStreamingState.Streaming(
            url, 0L, 0L, 1, 1, 0f, 0f, selectedFileIndex = 3,
        )
        assertFalse(runtime.ownsTorrentRoute())
        runtime.p2pRouteOwner = runtime.sourcePlaybackKey
        fun auto(title: String) = resolveAutoPlaybackEngine(AndroidPlaybackEngine.Auto, "kitsu:1", null,
            null, null, title, emptyList(), null, url, runtime.ownsTorrentRoute())
        assertEquals(AndroidPlaybackEngine.Libmpv, auto("SDR"))
        assertEquals(AndroidPlaybackEngine.ExoPlayer, auto("Dolby Vision"))
        runtime.activeTorrentFileIdx = 4
        assertFalse(runtime.ownsTorrentRoute())
        assertEquals(AndroidPlaybackEngine.ExoPlayer, auto("SDR"))
        assertFalse(runtime.maybeFailoverPlaybackEngine(true))
    }

    private fun failoverRuntime(): PlayerScreenRuntime = runtime().apply {
        playerController = FakeController(playbackEngine = AndroidPlaybackEngine.ExoPlayer)
        playerSettingsUiState = playerSettingsUiState.copy(autoSwitchPlaybackEngineOnError = true)
    }

    private fun runtime() = PlayerScreenRuntime(
        PlayerScreenArgs(
            profileId = 1,
            title = "Title",
            sourceUrl = "file:///video.mp4",
            sourceAudioUrl = null,
            sourceHeaders = emptyMap(),
            sourceResponseHeaders = emptyMap(),
            streamType = null,
            providerName = "Provider",
            streamTitle = "Source",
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
            videoId = "tt1234567",
            parentMetaId = "tt1234567",
            parentMetaType = "movie",
            providerAddonId = null,
            torrentInfoHash = null,
            torrentFileIdx = null,
            torrentFilename = null,
            torrentTrackers = emptyList(),
            initialPositionMs = 0L,
            initialProgressFraction = null,
        ),
    ).apply {
        scope = this@PlayerEngineSwitchTrackPreferenceTest.scope
    }

    private class FakeController(
        override val playbackEngine: AndroidPlaybackEngine?,
        var exposedAudioTracks: List<AudioTrack> = emptyList(),
        var exposedSubtitleTracks: List<SubtitleTrack> = emptyList(),
        val grant: Boolean = false,
    ) : PlayerEngineController {
        override fun canReadContent(url: String) = grant
        val audioSelections = mutableListOf<Int>()
        val subtitleSelections = mutableListOf<Int>()

        override fun getAudioTracks(): List<AudioTrack> = exposedAudioTracks
        override fun getSubtitleTracks(): List<SubtitleTrack> = exposedSubtitleTracks
        override fun applyAudioLanguagePreferences(languages: List<String>) = Unit
        override fun selectAudioTrack(index: Int) {
            audioSelections += index
        }
        override fun selectSubtitleTrack(index: Int) {
            subtitleSelections += index
        }
        override fun play() = Unit
        override fun pause() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun seekBy(offsetMs: Long) = Unit
        override fun retry() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun setSubtitleUri(url: String) = Unit
        override fun clearExternalSubtitle() = Unit
        override fun clearExternalSubtitleAndSelect(trackIndex: Int) = Unit
    }
}
