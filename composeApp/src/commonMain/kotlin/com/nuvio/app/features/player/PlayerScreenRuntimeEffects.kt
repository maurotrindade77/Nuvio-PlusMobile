package com.nuvio.app.features.player

import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.ui.LocalFold
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.party.PartyRepository
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.shuffle.EpisodeShuffleRepository
import com.nuvio.app.features.shuffle.ShuffleSurface
import com.nuvio.app.features.shuffle.watchedShuffleEpisodes
import com.nuvio.app.features.shuffle.shuffleEpisodeProgress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.addons.AddonPlayerAction
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.downloads.DownloadsRepository
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.nuvio.app.features.library.LibraryClock
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.P2pStreamRequest
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.player.skip.SkipInterval
import com.nuvio.app.features.player.skip.SkipIntroRepository
import com.nuvio.app.features.player.skip.segmentCategory
import com.nuvio.app.features.player.skip.shouldAutoSkip
import com.nuvio.app.features.player.skip.internalSkipAction
import com.nuvio.app.features.player.skip.intervalsAtSeekPositions
import com.nuvio.app.features.servers.ServerPlayback
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.streams.BingeGroupCacheRepository
import com.nuvio.app.features.streams.StreamLinkCacheRepository
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.hasExpiredPlaybackTimestamp
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watching.application.WatchingState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

private const val SKIP_INTERVAL_RESOLVE_TIMEOUT_MS = 15_000L

/**
 * Coarse view of the playback snapshot. The engine publishes a snapshot every 250ms, while the
 * effects below only care about the state flags and about the position at second granularity.
 */
private data class PlayerSnapshotSignals(
    val isPlaying: Boolean,
    val isLoading: Boolean,
    val isEnded: Boolean,
    val durationMs: Long,
    val positionSeconds: Long,
)

/**
 * True when the app already knows it has no usable connection. Unknown/Checking states are
 * treated as "not offline" so we never suppress work we are not sure about.
 */
internal fun isNetworkOffline(): Boolean =
    NetworkStatusRepository.uiState.value.condition == NetworkCondition.NoInternet

@Composable
private fun rememberNetworkCondition(): NetworkCondition {
    val uiState by remember { NetworkStatusRepository.uiState }.collectAsStateWithLifecycle()
    return uiState.condition
}

@Composable
internal fun PlayerScreenRuntime.BindPlayerRuntimeEffects() {
    BindSleepTimer()
    val networkCondition = rememberNetworkCondition()
    val currentFeedback = liveGestureFeedback ?: gestureFeedback
    LaunchedEffect(currentFeedback) {
        if (currentFeedback != null) {
            renderedGestureFeedback = currentFeedback
        }
    }

    val offline = networkCondition == NetworkCondition.NoInternet
    val useLocalLibrary = isSeries && activeSourceUrl.startsWith("file:", ignoreCase = true) &&
        (offline || playerMetaVideos.isEmpty())
    LaunchedEffect(useLocalLibrary, parentMetaId, profileId) {
        savedEpisodeVideos = emptyList()
        if (!useLocalLibrary) return@LaunchedEffect
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
            .map { state -> state.items.filter { it.isPlayable && it.parentMetaId == parentMetaId && it.isEpisode } }
            .distinctUntilChanged()
            .collect { saved -> savedEpisodeVideos = saved.savedEpisodesFor(parentMetaId) }
    }

    LaunchedEffect(parentMetaType, parentMetaId, offline) {
        if (parentMetaId.startsWith(com.nuvio.app.LIVE_PREFIX)) return@LaunchedEffect
        playerMeta = MetaDetailsRepository.peek(parentMetaType, parentMetaId)
        playerMetaVideos = playerMeta?.videos.orEmpty()
        if (!offline && playerMetaVideos.isEmpty()) {
            MetaDetailsRepository.fetch(parentMetaType, parentMetaId)?.let { meta ->
                playerMeta = meta
                playerMetaVideos = meta.videos
            }
        }
    }

    LaunchedEffect(metaUiState.meta, parentMetaType, parentMetaId) {
        val currentMeta = metaUiState.meta ?: return@LaunchedEffect
        if (currentMeta.type == parentMetaType && currentMeta.id == parentMetaId) {
            playerMeta = currentMeta
            playerMetaVideos = currentMeta.videos
        }
    }

    LaunchedEffect(currentStreamBingeGroup, currentStreamFilename, currentStreamInfoHash, parentMetaId) {
        val bg = currentStreamBingeGroup
        if (bg != null && parentMetaId.isNotBlank()) {
            BingeGroupCacheRepository.save(parentMetaId, bg, currentStreamFilename, currentStreamInfoHash)
        }
    }

    LaunchedEffect(profileId, activeVideoId) {
        credentialRenewal.resetSession()
    }

    LaunchedEffect(activePlaybackKey, activeSourceUrl, activeSourceAudioUrl, activeSourceHeaders, activeSourceResponseHeaders) {
        errorMessage = null
        manifestErrorKey = null
        if (renewedManifest?.first != activePlaybackKey) renewedManifest = null
        playerController = null
        playerControllerSourceUrl = null
        playbackSnapshot = PlayerPlaybackSnapshot()
        playbackSnapshotKey = null
        cancelNextEpisodeAutoPlay()
        isScrubbingTimeline = false
        scrubbingPositionMs = null
        liveGestureFeedback = null
        renderedGestureFeedback = null
        lockedOverlayVisible = false
        credentialRefreshJob?.cancel()
        credentialRefreshJob = null
        credentialRefreshAttemptedSourceUrl = null
        initialLoadCompleted = false
        lastProgressPersistEpochMs = 0L
        previousIsPlaying = false
        pendingSeekScrobbleRestart = false
        seekProgressSyncJob?.cancel()
        seekProgressSyncJob = null
        accumulatedSeekResetJob?.cancel()
        accumulatedSeekResetJob = null
        accumulatedSeekState = null
        speedBoostRestoreSpeed = null
        preferredAudioSelectionApplied = false
        appliedAudioPreferences = null
        preferredSubtitleSelectionApplied = false
        isUserExplicitAudioSelection = false
        isUserExplicitSubtitleSelection = false
        hasScannedTextTracksOnce = false
        selectedSubtitleIndex = -1
        selectedAddonSubtitleId = null
        useCustomSubtitles = false
        showSourcesPanel = false
        showEpisodesPanel = false
        showChaptersPanel = false
        chapters = emptyList()
        chaptersLoadedForSourceUrl = null
        clearChapterSkipState()
        episodeStreamsPanelState = EpisodeStreamsPanelState()
        PlayerStreamsRepository.clearEpisodeStreams()
        resetAddonSubtitlesIfSourceChanged()
        WatchProgressRepository.ensureLoaded()

        // A source that does not finish loading within the configured time counts as failed when
        // falling back to the next source. It has an effect only where that fallback applies.
        val startupTimeoutSeconds = playerSettingsUiState.streamAutoPlayFallbackStartupTimeoutSeconds
        delay(startupTimeoutSeconds * 1_000L)
        if (!initialLoadCompleted && errorMessage == null && renewedManifest?.second?.active != true &&
            !(playbackSnapshotKey == activePlaybackKey && playbackSnapshot.supervisingOpening)
        ) {
            tryFallbackToNextSourceAfterError(
                getString(Res.string.player_error_source_startup_timeout, startupTimeoutSeconds),
            )
        }
    }

    LaunchedEffect(
        sourcePlaybackKey,
        activeTorrentInfoHash,
        activeTorrentFileIdx,
        activeTorrentFilename,
        activeTorrentTrackers,
        p2pSettingsUiState.p2pEnabled,
    ) {
        val routeOwner = sourcePlaybackKey
        p2pRouteOwner = null
        val infoHash = activeTorrentInfoHash
        if (infoHash == null) {
            p2pResolvedSourceUrl = null
            P2pStreamingEngine.stopStream()
            return@LaunchedEffect
        }
        if (!P2pSettingsRepository.isVisible || !p2pSettingsUiState.p2pEnabled) {
            p2pResolvedSourceUrl = null
            P2pStreamingEngine.stopStream()
            return@LaunchedEffect
        }

        p2pResolvedSourceUrl = null
        val requestedFileIdx = activeTorrentFileIdx
        val requestedFilename = activeTorrentFilename
        val requestedTrackers = activeTorrentTrackers
        errorMessage = null
        playerController = null
        playerControllerSourceUrl = null
        playbackSnapshot = PlayerPlaybackSnapshot()
        initialLoadCompleted = false

        recordPlaybackSourceAction(PlaybackSourceAction.StartTorrent)
        try {
            val localUrl = P2pStreamingEngine.startStream(
                P2pStreamRequest(
                    infoHash = infoHash,
                    fileIdx = requestedFileIdx,
                    filename = requestedFilename,
                    trackers = requestedTrackers,
                ),
            )
            if (sourcePlaybackKey == routeOwner && activeTorrentFilename == requestedFilename) {
                activeSourceAudioUrl = null
                activeSourceHeaders = emptyMap()
                activeSourceResponseHeaders = emptyMap()
                p2pRouteOwner = routeOwner
                p2pResolvedSourceUrl = localUrl
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (sourcePlaybackKey != routeOwner) return@LaunchedEffect
            recordPlaybackSourceAction(PlaybackSourceAction.TorrentFailed)
            errorMessage = getString(
                Res.string.player_error_failed_start_torrent,
                error.message ?: genericUnknownLabel,
            )
            controlsVisible = !playerControlsLocked
            initialLoadCompleted = true
        }
    }

    LaunchedEffect(p2pStreamingState, activeTorrentInfoHash) {
        val state = p2pStreamingState
        if (activeTorrentInfoHash != null && state is P2pStreamingState.Error) {
            p2pResolvedSourceUrl = null
            playerController = null
            playerControllerSourceUrl = null
            playbackSnapshot = PlayerPlaybackSnapshot()
            initialLoadCompleted = true
            errorMessage = getString(Res.string.player_error_torrent, state.message)
            controlsVisible = !playerControlsLocked
        }
    }

    LaunchedEffect(playbackSession.videoId) {
        subtitleDelayMs = PlayerTrackPreferenceStorage.loadSubtitleDelayMs(playbackSession.videoId) ?: 0
        subtitleAutoSyncState = SubtitleAutoSyncUiState()
    }

    LaunchedEffect(playerController, subtitleDelayMs) {
        playerController?.setSubtitleDelayMs(subtitleDelayMs)
    }

    BindAudioDelayEffects()
    BindAudioAmplificationEffects()
    BindNightModeEffects()

    LaunchedEffect(selectedAddonSubtitleId, useCustomSubtitles, activeSourceUrl) {
        subtitleAutoSyncState = SubtitleAutoSyncUiState()
    }

    val activeStyle = activeSubtitleStyle
    LaunchedEffect(playerController, activeStyle) {
        playerController?.applySubtitleStyle(activeStyle)
    }

    val subtitlePreferenceKey = listOf(
        playerSettingsUiState.preferredSubtitleLanguage,
        playerSettingsUiState.secondaryPreferredSubtitleLanguage.orEmpty(),
        subtitleStyle.useForcedSubtitles,
    ).joinToString("|")
    var lastSubtitlePreferenceKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(
        playerController,
        subtitlePreferenceKey,
        preferredSubtitleSelectionApplied,
        selectedSubtitleIndex,
        selectedAddonSubtitleId,
        useCustomSubtitles,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        val preferenceChanged = lastSubtitlePreferenceKey != null &&
            lastSubtitlePreferenceKey != subtitlePreferenceKey
        lastSubtitlePreferenceKey = subtitlePreferenceKey

        controller.applySubtitlePreferences(
            preferredLanguage = playerSettingsUiState.preferredSubtitleLanguage,
            secondaryPreferredLanguage = playerSettingsUiState.secondaryPreferredSubtitleLanguage,
            useForcedSubtitles = subtitleStyle.useForcedSubtitles,
            autoSelectionApplied = preferredSubtitleSelectionApplied,
            hasActiveSubtitle = selectedSubtitleIndex >= 0 || selectedAddonSubtitleId != null,
            useCustomSubtitles = useCustomSubtitles,
        )

        if (preferenceChanged) {
            preferredSubtitleSelectionApplied = false
            refreshTracks()
        }
    }

    LaunchedEffect(
        playerController,
        playerControllerSourceUrl,
        activeSourceUrl,
        title,
        activeStreamTitle,
        activeSeasonNumber,
        activeEpisodeNumber,
        activeEpisodeTitle,
        poster,
        background,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        if (playerControllerSourceUrl != activeSourceUrl) return@LaunchedEffect
        controller.updateNowPlayingMetadata(buildNowPlayingInfo())
    }

    LaunchedEffect(
        activeSourceUrl,
        p2pResolvedSourceUrl,
        addonSubtitleFetchKey,
        networkCondition,
    ) {
        if (activeSourceUrl.startsWith("file:") && externalSubtitles.isNotEmpty()) return@LaunchedEffect
        val fetchKey = addonSubtitleFetchKey ?: return@LaunchedEffect
        // For P2P streams, wait until the local engine URL is available before
        // triggering the fetch so that hash computation can use the real HTTP URL.
        if (activeTorrentInfoHash != null && p2pResolvedSourceUrl == null) return@LaunchedEffect
        val effectiveFetchKey = if (p2pResolvedSourceUrl != null) "$fetchKey|p2p" else fetchKey
        if (autoFetchedAddonSubtitlesForKey == effectiveFetchKey) return@LaunchedEffect
        // Offline: leave the key unset so the fetch can run once connectivity returns.
        if (isNetworkOffline()) return@LaunchedEffect
        autoFetchedAddonSubtitlesForKey = effectiveFetchKey
        fetchAddonSubtitlesForActiveItem()
    }

    LaunchedEffect(playerController, playerControllerSourceUrl, activeSourceUrl, preferredAudioLanguageTargets) {
        if (playerControllerSourceUrl == activeSourceUrl) {
            applyPreferredAudioTrack(preferredAudioLanguageTargets)
        }
    }

    LaunchedEffect(activeSourceUrl, preferredAudioLanguageTargets) {
        refreshServerTracks()
        applyPreferredServerAudioTrack()
    }

    LaunchedEffect(playbackSnapshot.isLoading, playerController, preferredAudioLanguageTargets) {
        if (!playbackSnapshot.isLoading && playerController != null) {
            refreshTracks()
        }
    }

    LaunchedEffect(playbackSnapshot.isLoading, playerController, playerControllerSourceUrl, activeSourceUrl) {
        if (!playbackSnapshot.isLoading) loadChaptersIfNeeded()
    }

    LaunchedEffect(
        playerController,
        playbackSnapshot.isLoading,
        preferredAudioSelectionApplied,
        preferredSubtitleSelectionApplied,
        trackPreferenceRestoreApplied,
        addonSubtitles,
        isLoadingAddonSubtitles,
    ) {
        if (playerController == null || playbackSnapshot.isLoading) {
            return@LaunchedEffect
        }
        if (trackPreferenceRestoreApplied && preferredAudioSelectionApplied && preferredSubtitleSelectionApplied) {
            // Addon subtitles usually arrive after the first selection pass; one of them may rank higher.
            if (addonSubtitles.isNotEmpty() && !isLoadingAddonSubtitles) refreshTracks()
            return@LaunchedEffect
        }

        repeat(10) {
            refreshTracks()
            if (trackPreferenceRestoreApplied && preferredAudioSelectionApplied && preferredSubtitleSelectionApplied) {
                return@LaunchedEffect
            }
            delay(300)
        }
    }

    // A pending carry-over is re-applied as soon as the new engine exposes its tracks; poll
    // briefly, then give up.
    LaunchedEffect(playerController, pendingEngineSwitchTrackPreference != null) {
        if (playerController == null) return@LaunchedEffect
        if (pendingEngineSwitchTrackPreference == null) return@LaunchedEffect

        repeat(30) {
            refreshTracks()
            if (pendingEngineSwitchTrackPreference == null) return@LaunchedEffect
            delay(300)
        }

        val pending = pendingEngineSwitchTrackPreference ?: return@LaunchedEffect
        if (playerController?.playbackEngine == pending.targetEngine) {
            // The new engine never exposed a matching track: drop the carry-over.
            clearPendingEngineSwitchTrackPreference()
        }    }

    LaunchedEffect(
        playerController,
        playerControllerSourceUrl,
        playbackSnapshotKey,
        playbackSnapshot.isLoading,
        playbackSnapshot.isOpening,
        playbackSnapshot.durationMs,
        activeInitialPositionMs,
        activeInitialProgressFraction,
        initialSeekApplied,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        if (playerControllerSourceUrl != activeSourceUrl) return@LaunchedEffect
        if (initialSeekApplied || playbackSnapshot.isLoading) return@LaunchedEffect
        // Before MPV_EVENT_FILE_LOADED a remote demuxer can be idle without reporting
        // buffering. A seek sent at that point is discarded, including on a paused load.
        if (controller.playbackEngine == AndroidPlaybackEngine.Libmpv &&
            (playbackSnapshotKey != activePlaybackKey || playbackSnapshot.isOpening)
        ) return@LaunchedEffect
        if (isPartySynced && PartyRepository.playback.value != null) {
            initialSeekApplied = true
            return@LaunchedEffect
        }

        val progressFraction = activeInitialProgressFraction
            ?.takeIf { it > 0f }
            ?.coerceIn(0f, 1f)
        val targetPositionMs = when {
            activeInitialPositionMs > 0L -> activeInitialPositionMs
            progressFraction != null && playbackSnapshot.durationMs > 0L -> {
                (playbackSnapshot.durationMs.toDouble() * progressFraction.toDouble()).toLong()
            }
            progressFraction != null -> return@LaunchedEffect
            else -> 0L
        }
        if (targetPositionMs <= 0L) {
            initialSeekApplied = true
            return@LaunchedEffect
        }

        controller.seekTo(targetPositionMs)
        initialSeekApplied = true
    }

    BindPlayerUiVisibilityEffects()
    BindPlayerMetadataAndSkipEffects()
    BindPartyEffects()

    DisposableEffect(activeSourceUrl) {
        val effectSourceUrl = activeSourceUrl
        onDispose {
            ServerPlayback.stop(effectSourceUrl)
            // Only the session that still plays this URL is closed; a newer one keeps playing.
            UsenetPlayback.release(effectSourceUrl)
        }
    }

    DisposableEffect(playbackSession.videoId, activeSourceUrl, activeSourceAudioUrl) {
        val effectVideoId = playbackSession.videoId
        val effectSourceUrl = activeSourceUrl
        val effectSourceAudioUrl = activeSourceAudioUrl
        onDispose {
            if (
                playbackSession.videoId == effectVideoId &&
                activeSourceUrl == effectSourceUrl &&
                activeSourceAudioUrl == effectSourceAudioUrl
            ) {
                flushWatchProgress()
            }
        }
    }

    DisposableEffect(Unit) {
        PlayerStreamsRepository.pauseSearchForPlayback()
        onDispose {
            args.launchId?.let { launchId ->
                PlayerLaunchStore.update(launchId) { currentLaunch(it) }
                // The player is gone: release the launch payload once the restore window has
                // passed (a configuration change recreates the composition and the player
                // re-reads its launch from the store).
                PlayerLaunchStore.markExited(launchId)
            }
            playerController?.clearNowPlayingInfo()
            P2pStreamingEngine.shutdown()
            cancelNextEpisodePreload()
            PlayerStreamsRepository.clearAll()
        }
    }
}

@Composable
private fun PlayerScreenRuntime.BindPlayerUiVisibilityEffects() {
    val folded = LocalFold.current != null

    // The engine publishes a playback snapshot every 250ms. Reading the raw snapshot here
    // would restart these effects four times per second, so the state flags and the position
    // are read through a derived state that only changes when the values really change.
    val snapshotSignals by remember(this) {
        derivedStateOf {
            val snapshot = playbackSnapshot
            PlayerSnapshotSignals(
                isPlaying = snapshot.isPlaying,
                isLoading = snapshot.isLoading,
                isEnded = snapshot.isEnded,
                durationMs = snapshot.durationMs,
                positionSeconds = snapshot.positionMs / 1000L,
            )
        }
    }

    LaunchedEffect(
        folded,
        controlsVisible,
        controlsActivityTick,
        isScrubbingTimeline,
        snapshotSignals.isPlaying,
        snapshotSignals.isLoading,
        showParentalGuide,
        errorMessage,
    ) {
        if (
            !controlsVisible ||
            isScrubbingTimeline ||
            !playbackSnapshot.isPlaying ||
            playbackSnapshot.isLoading ||
            showParentalGuide ||
            errorMessage != null
        ) {
            return@LaunchedEffect
        }
        delay(if (folded) 5000 else 3500)
        controlsVisible = false
    }

    LaunchedEffect(playerControlsLocked, lockedOverlayVisible) {
        if (!playerControlsLocked || !lockedOverlayVisible) return@LaunchedEffect
        delay(PlayerLockedOverlayDurationMs)
        lockedOverlayVisible = false
    }

    LaunchedEffect(
        playerSettingsUiState.pauseOverlayEnabled,
        snapshotSignals.isPlaying,
        snapshotSignals.isLoading,
        snapshotSignals.durationMs,
        errorMessage,
    ) {
        pausedOverlayVisible = false
        if (!playerSettingsUiState.pauseOverlayEnabled || playbackSnapshot.isPlaying || playbackSnapshot.isLoading || playbackSnapshot.durationMs <= 0L || errorMessage != null) {
            return@LaunchedEffect
        }
        delay(5000)
        pausedOverlayVisible = true
    }

    // Keyed on the position in whole seconds: the work below (server progress reporting, the
    // scrobble state machine and the 60s persist tick) does not need the 250ms resolution of
    // the engine snapshot, and restarting it that often steals time from the decoder.
    LaunchedEffect(
        snapshotSignals.positionSeconds,
        snapshotSignals.isPlaying,
        snapshotSignals.isLoading,
        snapshotSignals.isEnded,
        snapshotSignals.durationMs,
    ) {
        if (playbackSnapshot.sourceInterrupted) return@LaunchedEffect
        ServerPlayback.onPlaybackSnapshot(
            url = activeSourceUrl,
            positionMs = playbackSnapshot.positionMs,
            isPlaying = playbackSnapshot.isPlaying,
            isLoading = playbackSnapshot.isLoading,
            isEnded = playbackSnapshot.isEnded,
        )
        if (playbackSnapshot.isEnded) {
            flushWatchProgress(TrackingScrobbleAction.STOP, completionPercent = 100f)
            previousIsPlaying = false
            pendingSeekScrobbleRestart = false
            return@LaunchedEffect
        }

        if (previousIsPlaying && !playbackSnapshot.isPlaying && !playbackSnapshot.isLoading) {
            pendingSeekScrobbleRestart = false
            flushWatchProgress(TrackingScrobbleAction.PAUSE)
        }

        if (!previousIsPlaying && playbackSnapshot.isPlaying) {
            emitAddonPlayerEvent(AddonPlayerAction.START)
        }

        if (playbackSnapshot.isPlaying && pendingSeekScrobbleRestart) {
            pendingSeekScrobbleRestart = false
            if (hasRequestedScrobbleStartForCurrentItem) {
                emitTrackingSeekScrobbleStart()
            } else {
                emitTrackingScrobbleStart()
            }
        } else if (!previousIsPlaying && playbackSnapshot.isPlaying) {
            emitTrackingScrobbleStart()
        }

        if (!playbackSnapshot.isLoading) {
            previousIsPlaying = playbackSnapshot.isPlaying
        }
        if (playbackSnapshot.isPlaying) {
            persistPlaybackProgressTick()
        }
    }

    LaunchedEffect(stillWatchingCountdown != null, playbackSnapshot.isPlaying) {
        onStillWatchingPlaybackChanged(playbackSnapshot.isPlaying)
    }
}

@Composable
private fun PlayerScreenRuntime.BindPlayerMetadataAndSkipEffects() {
    val networkCondition = rememberNetworkCondition()
    val shuffleProfile by remember {
        EpisodeShuffleRepository.ensureLoaded()
        EpisodeShuffleRepository.uiState
    }.collectAsStateWithLifecycle()
    val shuffleSettings = remember(shuffleProfile, profileId, parentMetaId, parentMetaType) {
        val profile = if (profileId == com.nuvio.app.features.profiles.ProfileRepository.activeProfileId) shuffleProfile
            else EpisodeShuffleRepository.readProfile(profileId)
        profile.settings(parentMetaId, parentMetaType)
    }

    LaunchedEffect(
        activeVideoId,
        activeSeasonNumber,
        activeEpisodeNumber,
        parentMetaId,
        parentMetaType,
        playerSettingsUiState.showParentalGuide,
        networkCondition,
    ) {
        parentalWarnings = emptyList()
        showParentalGuide = false
        parentalGuideHasShown = false
        playbackStartedForParentalGuide = false

        // The guide is only shown when the setting is enabled, and it needs the network.
        if (!playerSettingsUiState.showParentalGuide) return@LaunchedEffect
        if (networkCondition != NetworkCondition.Online) return@LaunchedEffect

        val imdbId = resolveParentalGuideImdbId() ?: return@LaunchedEffect
        val guide = ParentalGuideRepository.getParentalGuide(imdbId) ?: return@LaunchedEffect
        parentalWarnings = buildParentalWarnings(guide, parentalGuideLabels)

        if (playbackSnapshot.isPlaying) {
            tryShowParentalGuide()
        }
    }

    LaunchedEffect(playbackSnapshot.isPlaying, parentalWarnings) {
        if (playbackSnapshot.isPlaying) {
            tryShowParentalGuide()
        }
    }

    val skipImdbId = parentMetaId.takeIf { it.matches(Regex("tt[0-9]+")) }
        ?: (metaUiState.meta ?: playerMeta)?.takeIf { it.id == parentMetaId }?.imdbId
            ?.takeIf { it.matches(Regex("tt[0-9]+")) }
    LaunchedEffect(
        activeVideoId, parentMetaId, parentMetaType, contentType, activeSeasonNumber, activeEpisodeNumber,
        profileId, skipImdbId, playerSettingsUiState.skipIntroEnabled, networkCondition,
    ) {
        skipIntervals = emptyList()
        contentEndIntervals = emptyList()
        apiSkipIntervals = emptyList()
        clearChapterSkipState()
        autoSkippedIntervals.clear()
        lastManualSkipSeekPositions = null
        activeSkipInterval = null
        skipIntervalDismissed = false
        showNextEpisodeCard = false
        nextEpisodeCardDismissed = false
        cancelNextEpisodeAutoPlay()

        val season = activeSeasonNumber
        val episode = activeEpisodeNumber
        val vid = activeVideoId
        if (isNetworkOffline()) return@LaunchedEffect
        val owner = profileId
        val parent = parentMetaId
        fun publishMarkers(markers: List<com.nuvio.app.features.player.skip.SkipInterval>) {
            if (activeVideoId != vid || parentMetaId != parent || activeSeasonNumber != season ||
                activeEpisodeNumber != episode || ProfileRepository.activeProfileId != owner ||
                isNetworkOffline()) return
            contentEndIntervals = markers
            if (!playerSettingsUiState.skipIntroEnabled) return
            apiSkipIntervals = markers
            recomputeMergedSkipIntervals()
        }
        val isMovie = (contentType ?: parentMetaType).equals("movie", ignoreCase = true)
        if (!playerSettingsUiState.skipIntroEnabled) {
            if (com.nuvio.app.features.simkl.SimklAuthRepository.uiState.value.mode ==
                com.nuvio.app.features.simkl.SimklConnectionMode.CONNECTED) {
                withTimeoutOrNull(SKIP_INTERVAL_RESOLVE_TIMEOUT_MS) {
                    publishMarkers(resolveCreditsMarkerIntervals(isMovie, vid))
                }
            }
            return@LaunchedEffect
        }
        if (isMovie) {
            val api = withTimeoutOrNull(SKIP_INTERVAL_RESOLVE_TIMEOUT_MS) {
                SkipIntroRepository.getMovieSkipIntervals(skipImdbId ?: parent, vid)
            } ?: return@LaunchedEffect
            publishMarkers(api)
            return@LaunchedEffect
        }
        if (season == null || episode == null || vid == null) return@LaunchedEffect

        launch {
            // Bounded so a slow provider never stalls the player.
            val intervals = withTimeoutOrNull(SKIP_INTERVAL_RESOLVE_TIMEOUT_MS) {
                val imdbFromContent = skipImdbId
                when {
                    vid.startsWith("mal:") -> {
                        val malId = vid.removePrefix("mal:").substringBefore(':')
                        SkipIntroRepository.getSkipIntervalsForMal(malId = malId, episode = episode, imdbId = imdbFromContent, imdbSeason = season, imdbEpisode = episode)
                    }
                    vid.startsWith("kitsu:") -> {
                        val kitsuId = vid.removePrefix("kitsu:").substringBefore(':')
                        SkipIntroRepository.getSkipIntervalsForKitsu(kitsuId = kitsuId, episode = episode, imdbId = imdbFromContent, imdbSeason = season, imdbEpisode = episode)
                    }
                    else -> SkipIntroRepository.getSkipIntervals(
                        imdbId = vid.substringBefore(':').takeIf { it.matches(Regex("tt[0-9]+")) } ?: skipImdbId,
                        season = season,
                        episode = episode,
                        onIntroDb = ::publishMarkers,
                    )
                }
            }
            publishMarkers(intervals ?: return@launch)
        }
    }

    LaunchedEffect(
        playbackSnapshot.positionMs, playbackSnapshot.durationMs, playbackSnapshot.isPlaying, skipIntervals,
        playerSettingsUiState.autoSkipSegmentTypes,
        playerSettingsUiState.skipIntroEnabled, isScrubbingTimeline, initialSeekApplied,
        lastManualSkipSeekPositions,
    ) {
        recomputeChapterSkipIntervalsIfNeeded()
        if (skipIntervals.isEmpty()) {
            activeSkipInterval = null
            return@LaunchedEffect
        }
        val positionSec = playbackSnapshot.positionMs / 1000.0
        lastManualSkipSeekPositions?.let { (fromMs, toMs) ->
            autoSkippedIntervals += skipIntervals.intervalsAtSeekPositions(fromMs, toMs)
        }
        val current = skipIntervals.firstOrNull { interval ->
            positionSec >= interval.startTime && positionSec < interval.endTime &&
                interval.internalSkipAction(skipIntervals, playbackSnapshot.durationMs) != null
        }
        if (current != activeSkipInterval) {
            if (current != null) {
                // Keep dismissed state when replacing same segment type (e.g. API recap -> chapter recap)
                val keepDismissed = activeSkipInterval != null &&
                    segmentCategory(activeSkipInterval?.type ?: "") == segmentCategory(current.type)
                activeSkipInterval = current
                if (!keepDismissed) skipIntervalDismissed = false
            } else if (activeSkipInterval != null) {
                // Position is outside all intervals. Keep the button only if the same type
                // starts within 2s (chapter replacing API with a slightly later start).
                val posSec = playbackSnapshot.positionMs / 1000.0
                val nearby = skipIntervals.firstOrNull {
                    segmentCategory(it.type) == segmentCategory(activeSkipInterval?.type ?: "") &&
                        posSec < it.startTime &&
                        it.startTime - posSec <= 2.0
                }
                if (nearby != null) {
                    activeSkipInterval = nearby
                } else {
                    activeSkipInterval = null
                    skipIntervalDismissed = false
                }
            }
        }
        val controller = playerController
        if (current != null && controller != null &&
            playerControllerSourceUrl == activeSourceUrl &&
            playerSettingsUiState.skipIntroEnabled && playbackSnapshot.isPlaying &&
            !isScrubbingTimeline && initialSeekApplied && !isPartyControlLocked &&
            current.shouldAutoSkip(playerSettingsUiState.autoSkipSegmentTypes) &&
            current !in autoSkippedIntervals
        ) {
            val durationMs = playbackSnapshot.durationMs
            val rawMs = current.internalSkipAction(skipIntervals, durationMs)?.targetMs ?: return@LaunchedEffect
            val seekPositionMs = if (durationMs > 0L) rawMs.coerceAtMost(durationMs - 1) else rawMs
            val notification = current.autoSkipNotificationMessage(seekPositionMs)
            autoSkippedIntervals.add(current)
            controller.seekTo(seekPositionMs)
            scheduleProgressSyncAfterSeek()
            publishPartyPlayback(positionMs = seekPositionMs)
            skipIntervalDismissed = true
            notification?.let { NuvioToastController.show(it, AUTO_SKIP_NOTIFICATION_DURATION_MS) }
        }
    }

    LaunchedEffect(
        availableEpisodes, usingSavedEpisodes, playerMetaVideos,
        shuffleSettings,
        profileId,
        parentMetaId,
        activeSeasonNumber,
        activeEpisodeNumber,
        watchProgressUiState.entries,
        watchedUiState.watchedKeys,
    ) {
        if (!isSeries || availableEpisodes.isEmpty()) {
            nextEpisodeInfo = null
            return@LaunchedEffect
        }
        val curSeason = activeSeasonNumber ?: return@LaunchedEffect
        val curEpisode = activeEpisodeNumber ?: return@LaunchedEffect
        val nextVideo = if (shuffleSettings.enabled) {
            EpisodeShuffleRepository.shuffle.select(
                profileId, parentMetaId, availableEpisodes, shuffleSettings.includeWatched,
                watchedShuffleEpisodes(parentMetaId, parentMetaType, availableEpisodes, watchedUiState.watchedKeys),
                shuffleEpisodeProgress(parentMetaId, watchProgressUiState.entries),
                ShuffleSurface.PLAYBACK, current = curSeason to curEpisode,
            )
        } else {
            EpisodeShuffleRepository.shuffle.clearSelection(profileId, parentMetaId, ShuffleSurface.PLAYBACK)
            if (usingSavedEpisodes) {
                availableEpisodes.nextSavedEpisode(curSeason, curEpisode, playerMetaVideos)
            } else PlayerNextEpisodeRules.resolveNextEpisode(
                videos = availableEpisodes,
                currentSeason = curSeason,
                currentEpisode = curEpisode,
            )
        }
        val nextSeason = nextVideo?.season
        val nextEpisode = nextVideo?.episode
        nextEpisodeInfo = if (nextVideo != null && nextSeason != null && nextEpisode != null) {
            val playbackVideoId = buildPlaybackVideoId(
                parentMetaId = parentMetaId,
                seasonNumber = nextSeason,
                episodeNumber = nextEpisode,
                fallbackVideoId = nextVideo.id,
            )
            val isWatched = watchProgressUiState.progressForVideo(
                videoId = playbackVideoId,
                parentMetaId = parentMetaId,
                seasonNumber = nextSeason,
                episodeNumber = nextEpisode,
            )?.isEffectivelyCompleted == true || WatchingState.isEpisodeWatched(
                watchedKeys = watchedUiState.watchedKeys,
                metaType = parentMetaType,
                metaId = parentMetaId,
                episode = nextVideo,
            )
            val released = if (usingSavedEpisodes) nextVideo.releaseFromCatalogue(playerMetaVideos) else nextVideo.released
            val hasAired = PlayerNextEpisodeRules.hasEpisodeAired(released)
            NextEpisodeInfo(
                videoId = nextVideo.id,
                season = nextSeason,
                episode = nextEpisode,
                title = nextVideo.title,
                thumbnail = nextVideo.thumbnail,
                overview = nextVideo.overview,
                released = released,
                hasAired = hasAired,
                isWatched = isWatched,
                unairedMessage = if (!hasAired) {
                    "$airsPrefix ${released ?: tbaLabel}"
                } else null,
            )
        } else null
    }

    LaunchedEffect(activeVideoId, activeSeasonNumber, activeEpisodeNumber, profileId) {
        manualNextEpisodeId = null
    }

    LaunchedEffect(playbackSnapshot.isEnded) {
        if (playbackSnapshot.isEnded && nextEpisodeCardDismissed &&
            manualNextEpisodeId != nextEpisodeInfo?.videoId &&
            playerSettingsUiState.streamAutoPlayNextEpisodeEnabled &&
            nextEpisodeInfo?.hasAired == true
        ) {
            nextEpisodeCardDismissed = false
        }
    }

    LaunchedEffect(
        activePlaybackKey,
        playbackSnapshot,
        playbackSnapshotKey,
        initialSeekApplied,
        isScrubbingTimeline,
        errorMessage,
        nextEpisodeInfo,
        skipIntervals,
        playerSettingsUiState.nextEpisodeThresholdMode,
        playerSettingsUiState.nextEpisodeThresholdPercent,
        playerSettingsUiState.nextEpisodeThresholdMinutesBeforeEnd,
        playerSettingsUiState.streamAutoPlayNextEpisodeEnabled,
        nextEpisodeCardDismissed,
        sleepTimer,
        showSleepTimerDialog,
    ) {
        val shouldShow = nextEpisodeInfo != null && !nextEpisodeCardDismissed &&
            manualNextEpisodeId != nextEpisodeInfo?.videoId && isAtNextEpisodeThreshold()
        if (nextEpisodeAutoPlayAutomatic &&
            (!shouldShow || !playerSettingsUiState.streamAutoPlayNextEpisodeEnabled)
        ) {
            cancelNextEpisodeAutoPlay()
        }
        if (shouldShow && !showNextEpisodeCard) {
            showNextEpisodeCard = true
            if (playerSettingsUiState.streamAutoPlayNextEpisodeEnabled && nextEpisodeInfo?.hasAired == true && !isPartyControlLocked) {
                if (shouldConfirmNextEpisode()) enterStillWatchingPrompt() else playNextEpisode(automatic = true)
            }
        } else if (!shouldShow && stillWatchingCountdown == null) {
            showNextEpisodeCard = false
        }
    }
}

/**
 * Resolves the credits marker of the current item for the tracker, without regard for the skip
 * buttons: a playback that reached the credits is over, whatever the skip settings say. The repository
 * caches the answer, so with skipping on this is the same request the skip button makes, not a second
 * one.
 */
private suspend fun PlayerScreenRuntime.resolveCreditsMarkerIntervals(
    isMovie: Boolean,
    vid: String?,
): List<SkipInterval> {
    if (isMovie) {
        return SkipIntroRepository.getMovieSkipIntervals(
            contentId = parentMetaId,
            videoId = vid,
            requireSkipIntroEnabled = false,
        )
    }
    val season = activeSeasonNumber
    val episode = activeEpisodeNumber
    if (season == null || episode == null || vid == null) return emptyList()
    val imdbFromContent = parentMetaId.takeIf { it.startsWith("tt") }
        ?: (metaUiState.meta ?: playerMeta)
            ?.takeIf { it.id == parentMetaId }
            ?.imdbId
            ?.takeIf { it.startsWith("tt") }
    return when {
        vid.startsWith("mal:") -> SkipIntroRepository.getSkipIntervalsForMal(
            malId = vid.removePrefix("mal:").substringBefore(':'),
            episode = episode,
            requireSkipIntroEnabled = false,
            imdbId = imdbFromContent,
            imdbSeason = season,
            imdbEpisode = episode,
        )
        vid.startsWith("kitsu:") -> SkipIntroRepository.getSkipIntervalsForKitsu(
            kitsuId = vid.removePrefix("kitsu:").substringBefore(':'),
            episode = episode,
            requireSkipIntroEnabled = false,
            imdbId = imdbFromContent,
            imdbSeason = season,
            imdbEpisode = episode,
        )
        else -> SkipIntroRepository.getSkipIntervals(
            imdbId = vid.substringBefore(':').takeIf { it.startsWith("tt") },
            season = season,
            episode = episode,
            requireSkipIntroEnabled = false,
        )
    }
}

private fun PlayerScreenRuntime.buildNowPlayingInfo(): PlayerNowPlayingInfo {
    val isEpisode = activeSeasonNumber != null && activeEpisodeNumber != null
    return PlayerNowPlayingInfo(
        title = title.ifBlank { activeStreamTitle },
        subtitle = buildNowPlayingSubtitle(
            isEpisode = isEpisode,
            seasonNumber = activeSeasonNumber,
            episodeNumber = activeEpisodeNumber,
            episodeTitle = activeEpisodeTitle,
        ),
        artworkUrl = firstNonBlankUrl(poster, background),
    )
}

private fun buildNowPlayingSubtitle(
    isEpisode: Boolean,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
): String? {
    if (!isEpisode) return null

    val episodeParts = buildList {
        localizedSeasonEpisodeCode(seasonNumber, episodeNumber)?.let { add(it) }
        episodeTitle?.takeIf { it.isNotBlank() }?.let { add(it) }
    }

    return when (episodeParts.size) {
        0 -> null
        1 -> episodeParts.first()
        else -> "${episodeParts[0]} - ${episodeParts[1]}"
    }
}

private fun firstNonBlankUrl(vararg values: String?): String? =
    values.firstOrNull { !it.isNullOrBlank() }?.trim()

internal fun PlayerScreenRuntime.removeFailedStreamFromCache() {
    val currentVideoId = activeVideoId ?: return
    val cacheKey = StreamLinkCacheRepository.contentKey(
        type = contentType ?: parentMetaType,
        videoId = currentVideoId,
        parentMetaId = parentMetaId,
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
    )
    StreamLinkCacheRepository.remove(cacheKey)
}

internal fun playbackHttpStatus(message: String?): Int? =
    message?.takeIf { it.startsWith("HTTP ") }?.substring(5)?.take(3)?.toIntOrNull()

/** Restores a proven expired source or a confirmed live session interrupted by a short replacement. */
internal fun PlayerScreenRuntime.tryRefreshExpiredLinkAfterError(
    message: String?,
    interruptedContent: Boolean = false,
    manifest: LiveManifestSession? = null,
): Boolean {
    if (manifest != null && (manifest.remainingMs == 0L || activeSourceAudioUrl != null)) return false
    if (ServerStreams.isServerSourceId(activeProviderAddonId)) {
        return !interruptedContent && retryServerSourceAfterError(message)
    }
    if (credentialRefreshJob?.isActive == true) return true
    val failedUrl = activeSourceUrl
    if (failedUrl.isBlank()) return false
    val fromLinkCache = failedUrl == linkCacheSourceUrl
    val status = playbackHttpStatus(message)
    val expired = status == 404 && (fromLinkCache || failedUrl.hasExpiredPlaybackTimestamp(LibraryClock.nowEpochMs()))
    if (!interruptedContent && status != 410 && !expired) return false

    val currentVideoId = activeVideoId ?: return false
    val expectedProviderAddonId = activeProviderAddonId?.takeIf { it.isNotBlank() } ?: return false
    if (!credentialRenewal.begin(failedUrl)) return false
    linkCacheSourceUrl = null
    removeFailedStreamFromCache()

    val expectedPlaybackKey = activePlaybackKey
    val expectedProfile = ProfileRepository.activeProfileId
    val expectedHttpPolicy = PlaybackHttpPolicy.state.value
    val expectedProviderName = activeProviderName
    val expectedStreamTitle = activeStreamTitle
    val expectedBingeGroup = currentStreamBingeGroup
    val expectedInfoHash = activeStream?.p2pInfoHash ?: currentStreamInfoHash
    val expectedFilename = activeStream?.behaviorHints?.filename ?: currentStreamFilename
    val expectedFileIdx = activeStream?.p2pFileIdx
    val type = contentType ?: parentMetaType
    val season = activeSeasonNumber
    val episode = activeEpisodeNumber

    errorMessage = null
    controlsVisible = !playerControlsLocked

    fun stillCurrent(): Boolean = activePlaybackKey == expectedPlaybackKey &&
        activeVideoId == currentVideoId && activeSourceUrl == failedUrl &&
        activeProviderAddonId == expectedProviderAddonId && ProfileRepository.activeProfileId == expectedProfile &&
        PlaybackHttpPolicy.state.value == expectedHttpPolicy

    credentialRefreshJob = scope.launch {
        val replacement = try {
            withTimeoutOrNull(minOf(15_000L, manifest?.remainingMs ?: Long.MAX_VALUE)) {
                val streams = PlayerStreamsRepository.renewAddonSource(type, currentVideoId, expectedProviderAddonId)
                if (!stillCurrent()) return@withTimeoutOrNull null
                val candidate = findCredentialRefreshCandidate(
                    streams = streams,
                    failedUrl = failedUrl,
                    expectedProviderAddonId = expectedProviderAddonId,
                    expectedProviderName = expectedProviderName,
                    expectedStreamTitle = expectedStreamTitle,
                    expectedBingeGroup = expectedBingeGroup,
                    expectedInfoHash = expectedInfoHash,
                    expectedFilename = expectedFilename,
                    expectedFileIdx = expectedFileIdx,
                ) ?: return@withTimeoutOrNull null
                val unresolved = if (candidate.debridResolved) candidate.copy(url = null, debridResolved = false) else candidate
                when (val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                    stream = unresolved,
                    season = season,
                    episode = episode,
                    forceRefresh = true,
                )) {
                    is DirectDebridPlayableResult.Success -> resolved.stream
                    else -> null
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

        if (!stillCurrent()) return@launch
        val url = replacement?.playableDirectUrl
        if (replacement != null && url != null && validReplacementTarget(url) && credentialRenewal.accepts(url) &&
            manifest?.remainingMs != 0L
        ) {
            if (manifest != null) rememberCurrentTrackPreferenceForEngineSwitch(AndroidPlaybackEngine.ExoPlayer)
            recordPlaybackSourceAction(PlaybackSourceAction.RecoverSource)
            playReplacementSource(replacement, url, currentVideoId)
            if (manifest != null) {
                activeInitialPositionMs = 0L
                activeInitialProgressFraction = null
                renewedManifest = activePlaybackKey to manifest
                pendingEngineSwitchTrackPreference = pendingEngineSwitchTrackPreference?.copy(sourceIdentity = activePlaybackIdentity)
            }
        } else if (interruptedContent) {
            if (manifest != null) {
                recordPlaybackSourceAction(PlaybackSourceAction.ManifestUnavailable)
                manifestErrorKey = activePlaybackKey
            }
            errorMessage = message
        } else {
            showErrorUnlessSourceFallback(message)
        }
    }
    return true
}

private fun PlayerScreenRuntime.retryServerSourceAfterError(message: String?): Boolean {
    if (credentialRefreshJob?.isActive == true) return true
    val failedUrl = activeSourceUrl
    if (credentialRefreshAttemptedSourceUrl == failedUrl) return false
    credentialRefreshAttemptedSourceUrl = failedUrl
    val savedPositionMs = playbackSnapshot.positionMs.coerceAtLeast(0L)
    errorMessage = null
    credentialRefreshJob = scope.launch {
        val playback = ServerPlayback.fallback(failedUrl)
        if (playback == null) {
            errorMessage = message
            controlsVisible = !playerControlsLocked
            return@launch
        }
        externalSubtitles = playback.subtitles
        activeSourceUrl = playback.url
        activeSourceHeaders = playback.headers
        activeInitialPositionMs = savedPositionMs
        activeInitialProgressFraction = null
    }
    return true
}

internal fun findCredentialRefreshCandidate(
    streams: List<StreamItem>,
    failedUrl: String,
    expectedProviderAddonId: String?,
    expectedProviderName: String,
    expectedStreamTitle: String,
    expectedBingeGroup: String?,
    expectedInfoHash: String? = null,
    expectedFilename: String? = null,
    expectedFileIdx: Int? = null,
    canResolveDebrid: (StreamItem) -> Boolean = DirectDebridPlaybackResolver::shouldResolveToPlayableStream,
): StreamItem? {
    val matches = streams.mapNotNull { stream ->
        val hasFreshUrl = stream.playableDirectUrl?.let { it.isNotBlank() && it.substringBefore('#') != failedUrl.substringBefore('#') } == true
        if (!hasFreshUrl && !stream.debridResolved && !canResolveDebrid(stream)) return@mapNotNull null
        val providerMatches = if (!expectedProviderAddonId.isNullOrBlank()) {
            stream.addonId == expectedProviderAddonId
        } else {
            stream.addonName == expectedProviderName
        }
        if (!providerMatches) return@mapNotNull null

        val sameHash = !expectedInfoHash.isNullOrBlank() && stream.p2pInfoHash.equals(expectedInfoHash, ignoreCase = true)
        val sameFilename = !expectedFilename.isNullOrBlank() && stream.behaviorHints.filename == expectedFilename
        val sameTitle = expectedStreamTitle.isNotBlank() && expectedStreamTitle != "Stream" && stream.streamLabel == expectedStreamTitle
        val sameBingeGroup = !expectedBingeGroup.isNullOrBlank() && stream.behaviorHints.bingeGroup == expectedBingeGroup
        if (!expectedInfoHash.isNullOrBlank() && !sameHash) return@mapNotNull null
        if (expectedFileIdx != null && stream.p2pFileIdx != expectedFileIdx) return@mapNotNull null
        val score = when {
            sameHash && sameFilename -> 5
            sameHash -> 4
            sameFilename && sameTitle -> 3
            sameFilename -> 2
            sameTitle && (expectedBingeGroup.isNullOrBlank() || sameBingeGroup) -> 1
            else -> return@mapNotNull null
        }
        score to stream
    }
    val highest = matches.maxOfOrNull { it.first } ?: return null
    return matches.filter { it.first == highest }.singleOrNull()?.second
}
