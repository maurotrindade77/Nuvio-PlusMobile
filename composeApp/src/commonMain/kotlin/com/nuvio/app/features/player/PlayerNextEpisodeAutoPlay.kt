package com.nuvio.app.features.player

import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.debrid.DebridSettings
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.debrid.toastMessage
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamAutoPlayMode
import com.nuvio.app.features.streams.StreamAutoPlaySelector
import com.nuvio.app.features.streams.StreamAutoPlaySource
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal fun PlayerScreenRuntime.isAtNextEpisodeThreshold(): Boolean {
    if (blocksAutoAdvanceForSleep()) return false
    if (playbackSnapshotKey != activePlaybackKey || playbackSnapshot.isLoading ||
        !initialSeekApplied || isScrubbingTimeline || errorMessage != null ||
        isShortPlaceholderDuration(playbackSnapshot.durationMs)
    ) return false
    // Preload: trigger source fetch before the button appears
    if (playerSettingsUiState.preloadNextEpisodeSources && !nextEpisodePreloadTriggered &&
        nextEpisodeInfo != null && !isNetworkOffline() && !shouldConfirmNextEpisode() && stillWatchingCountdown == null
    ) {
        val preloadLeadMs = maxOf(playerSettingsUiState.streamAutoPlayTimeoutSeconds.toLong() * 1_000L, 10_000L)
            .coerceAtMost(30_000L)
        val shouldPreloadByCard = PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
            positionMs = playbackSnapshot.positionMs + preloadLeadMs,
            durationMs = playbackSnapshot.durationMs,
            skipIntervals = skipIntervals,
            thresholdMode = playerSettingsUiState.nextEpisodeThresholdMode,
            thresholdPercent = playerSettingsUiState.nextEpisodeThresholdPercent,
            thresholdMinutesBeforeEnd = playerSettingsUiState.nextEpisodeThresholdMinutesBeforeEnd,
        )
        val shouldPreloadByEnd = playbackSnapshot.durationMs > 0L &&
            (playbackSnapshot.durationMs - playbackSnapshot.positionMs) <= preloadLeadMs
        val postCreditsSkipStartMs = PlayerNextEpisodeRules.postCreditsSkipStartMs(
            skipIntervals = skipIntervals,
            durationMs = playbackSnapshot.durationMs,
        )
        val shouldPreloadByPostCreditsSkip = postCreditsSkipStartMs != null &&
            playbackSnapshot.positionMs + preloadLeadMs >= postCreditsSkipStartMs
        if (shouldPreloadByCard || shouldPreloadByEnd || shouldPreloadByPostCreditsSkip) {
            preloadNextEpisodeSources()
        }
    }
    return playbackSnapshot.isEnded || PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
        positionMs = playbackSnapshot.positionMs,
        durationMs = playbackSnapshot.durationMs,
        skipIntervals = skipIntervals,
        thresholdMode = playerSettingsUiState.nextEpisodeThresholdMode,
        thresholdPercent = playerSettingsUiState.nextEpisodeThresholdPercent,
        thresholdMinutesBeforeEnd = playerSettingsUiState.nextEpisodeThresholdMinutesBeforeEnd,
    )
}

internal fun PlayerScreenRuntime.cancelNextEpisodeAutoPlay() {
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    nextEpisodeAutoPlayAutomatic = false
    nextEpisodeAutoPlaySearching = false
    nextEpisodeAutoPlaySourceName = null
    nextEpisodeAutoPlayCountdown = null
}

// Keep the instance id (including configuration), even when two addons have the same name.
internal fun List<AddonStreamGroup>.nextEpisodeStreams(preferredId: String?): List<StreamItem> {
    if (preferredId.isNullOrBlank()) return flatMap { it.streams }
    val (preferred, remaining) = partition { it.addonId == preferredId }
    return (preferred + remaining).flatMap { it.streams }
}

internal fun List<AddonStreamGroup>.selectNextEpisodeStream(
    preferredId: String?,
    select: (List<StreamItem>) -> StreamItem?,
): StreamItem? {
    val ordered = nextEpisodeStreams(preferredId)
    if (ordered.isEmpty()) return null
    if (!preferredId.isNullOrBlank()) {
        val preferred = filter { it.addonId == preferredId }.flatMap { it.streams }
        if (preferred.isNotEmpty() && preferred.size < ordered.size) select(preferred)?.let { return it }
    }
    return select(ordered)
}

internal fun CoroutineScope.launchPlayerNextEpisodeAutoPlay(
    previousJob: Job?,
    nextEpisodeInfo: NextEpisodeInfo?,
    allEpisodes: List<MetaVideo>,
    onMissingLocalEpisode: (() -> Unit)?,
    parentMetaId: String,
    parentMetaType: String,
    contentType: String?,
    settings: PlayerSettingsUiState,
    currentStreamBingeGroup: String?,
    currentAddonId: String?,
    currentAddonName: String?,
    onDownloadedEpisodeSelected: (DownloadItem, MetaVideo) -> Unit,
    /** The source auto-play picked, the episode, and the sources tried before the source. */
    onEpisodeStreamSelected: (StreamItem, MetaVideo, PlayerSourceFallbackTried) -> Unit,
    onManualSelectionRequired: (MetaVideo) -> Unit,
    onSearchingChanged: (Boolean) -> Unit,
    onSourceNameChanged: (String?) -> Unit,
    onCountdownChanged: (Int?) -> Unit,
    onNextEpisodeCardVisibleChanged: (Boolean) -> Unit,
): Job? {
    val nextVideo = nextEpisodeInfo?.findIn(allEpisodes) ?: return null
    if (nextEpisodeInfo.hasAired != true) return null

    val downloadedNextEpisode = DownloadsRepository.findPlayableDownload(
        parentMetaId = parentMetaId,
        seasonNumber = nextVideo.season,
        episodeNumber = nextVideo.episode,
        videoId = nextVideo.id,
    )
    if (downloadedNextEpisode != null) {
        onDownloadedEpisodeSelected(downloadedNextEpisode, nextVideo)
        return null
    }

    // Offline: the auto-play fan-out is a network search, so skip it entirely.
    if (onMissingLocalEpisode != null) {
        onMissingLocalEpisode()
        return null
    }
    if (isNetworkOffline()) return null

    previousJob?.cancel()
    onSearchingChanged(true)
    onSourceNameChanged(null)
    onCountdownChanged(null)

    val type = contentType ?: parentMetaType
    val shouldAutoSelectInManualMode =
        settings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL &&
            (
                settings.streamAutoPlayNextEpisodeEnabled ||
                    settings.streamAutoPlayPreferBingeGroup
                )

    val bingeGroupOnlyManualMode =
        shouldAutoSelectInManualMode &&
            (!settings.streamAutoPlayNextEpisodeEnabled ||
                !settings.streamAutoPlayNextEpisodeFallbackEnabled) &&
            settings.streamAutoPlayPreferBingeGroup

    val effectiveMode = if (shouldAutoSelectInManualMode) {
        StreamAutoPlayMode.FIRST_STREAM
    } else {
        settings.streamAutoPlayMode
    }
    val effectiveSource = if (shouldAutoSelectInManualMode) {
        StreamAutoPlaySource.ALL_SOURCES
    } else {
        settings.streamAutoPlaySource
    }
    val effectiveSelectedAddons = if (shouldAutoSelectInManualMode) {
        emptySet()
    } else {
        settings.streamAutoPlaySelectedAddons
    }
    val effectiveSelectedPlugins = if (shouldAutoSelectInManualMode) {
        emptySet()
    } else {
        settings.streamAutoPlaySelectedPlugins
    }
    val effectiveRegex = if (shouldAutoSelectInManualMode) {
        ""
    } else {
        settings.streamAutoPlayRegex
    }
    val preferredBingeGroup = if (settings.streamAutoPlayPreferBingeGroup) {
        currentStreamBingeGroup
    } else {
        null
    }
    // The addon of the episode that is ending gets the first chance to supply the next one.
    val watchedAddonId = currentAddonId?.takeIf { it.isNotBlank() && settings.streamAutoPlayPreferBingeGroup }

    return launch {
        // Connectivity may have dropped between the request and the actual search.
        if (isNetworkOffline()) {
            onSearchingChanged(false)
            return@launch
        }

        if (effectiveMode == StreamAutoPlayMode.MANUAL) {
            PlayerStreamsRepository.loadEpisodeStreams(
                type = type,
                parentMetaId = parentMetaId,
                videoId = nextVideo.id,
                season = nextVideo.season,
                episode = nextVideo.episode,
            )
            onSearchingChanged(false)
            onNextEpisodeCardVisibleChanged(false)
            onManualSelectionRequired(nextVideo)
            return@launch
        }

        val installedAddonNames = AddonRepository.uiState.value.addons
            .enabledAddons()
            .map { it.displayTitle }
            .toSet() + UsenetPlayback.autoPlayAddonNames()
        val debridSettings = DebridSettingsRepository.snapshot()

        val timeoutSeconds = settings.streamAutoPlayTimeoutSeconds
        val watchedPassesFilters = currentAddonName != null && if (currentAddonName in installedAddonNames) {
            effectiveSource != StreamAutoPlaySource.ENABLED_PLUGINS_ONLY &&
                (effectiveSelectedAddons.isEmpty() || currentAddonName in effectiveSelectedAddons)
        } else {
            effectiveSource != StreamAutoPlaySource.INSTALLED_ADDONS_ONLY &&
                (effectiveSelectedPlugins.isEmpty() || currentAddonName in effectiveSelectedPlugins)
        }
        // Binge group matches ignore the source filters, so they are worth waiting for too.
        var holdForWatchedAddon = watchedAddonId != null &&
            timeoutSeconds != 0 &&
            (watchedPassesFilters || preferredBingeGroup != null)
        var autoSelectTriggered = false
        var timeoutElapsed = false
        var selectedStream: StreamItem? = null
        val autoSelectSettled = CompletableDeferred<Unit>()

        fun settleAutoSelect() {
            if (!autoSelectSettled.isCompleted) {
                autoSelectSettled.complete(Unit)
            }
        }

        fun selectStream(stream: StreamItem) {
            autoSelectTriggered = true
            selectedStream = stream
            settleAutoSelect()
        }

        fun finishWithoutSelection() {
            autoSelectTriggered = true
            settleAutoSelect()
        }

        fun trySelectStream(streams: List<StreamItem>): StreamItem? =
            StreamAutoPlaySelector.selectAutoPlayStream(
                streams = streams,
                mode = effectiveMode,
                regexPattern = effectiveRegex,
                source = effectiveSource,
                installedAddonNames = installedAddonNames,
                selectedAddons = effectiveSelectedAddons,
                selectedPlugins = effectiveSelectedPlugins,
                preferredBingeGroup = preferredBingeGroup,
                preferBingeGroupInSelection = settings.streamAutoPlayPreferBingeGroup,
                bingeGroupOnly = bingeGroupOnlyManualMode,
                debridEnabled = debridSettings.canResolvePlayableLinks,
                activeResolverProviderId = debridSettings.activeResolverProviderId,
            )

        fun tryFinalSelect(groups: List<AddonStreamGroup>): StreamItem? =
            groups.selectNextEpisodeStream(watchedAddonId, ::trySelectStream)

        fun tryBingeGroupOnly(streams: List<StreamItem>): StreamItem? =
            settings.matchPreviousGroup(streams, preferredBingeGroup, installedAddonNames, debridSettings)

        PlayerStreamsRepository.loadEpisodeStreams(
            type = type,
            parentMetaId = parentMetaId,
            videoId = nextVideo.id,
            season = nextVideo.season,
            episode = nextVideo.episode,
            preferredAddonId = watchedAddonId?.takeIf { holdForWatchedAddon && !preferredBingeGroup.isNullOrBlank() },
            accepts = { streams -> tryBingeGroupOnly(streams) != null },
        )

        val innerJob = launch {
            PlayerStreamsRepository.episodeStreamsState.collectLatest { state ->
                if (state.groups.isEmpty() && state.isAnyLoading) return@collectLatest

                val allStreams = state.groups.nextEpisodeStreams(watchedAddonId)
                if (state.groups.any { it.addonId == watchedAddonId && !it.isLoading }) {
                    holdForWatchedAddon = false
                }

                if (autoSelectTriggered || holdForWatchedAddon) {
                    // Already resolved, or still waiting for the watched addon.
                } else if (timeoutElapsed) {
                    tryFinalSelect(state.groups)?.let(::selectStream)
                } else if (allStreams.isNotEmpty()) {
                    val earlyMatch = tryBingeGroupOnly(allStreams)
                    if (earlyMatch != null) {
                        selectStream(earlyMatch)
                    }
                }

                if (!autoSelectTriggered && !state.isAnyLoading) {
                    holdForWatchedAddon = false
                    tryFinalSelect(state.groups)?.let(::selectStream)
                    if (!autoSelectTriggered) {
                        finishWithoutSelection()
                    }
                    return@collectLatest
                }

                if (autoSelectTriggered) return@collectLatest
            }
        }

        val timeoutMs = timeoutSeconds * 1_000L
        val isBoundedTimeout = timeoutSeconds in 1..30

        if (isBoundedTimeout) {
            // If streams are already cached (preload), autoSelectSettled
            // completes immediately. Don't wait the full timeout in that case.
            val settled = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { autoSelectSettled.await() }
            if (settled == null) {
                timeoutElapsed = true
                holdForWatchedAddon = false
                if (!autoSelectTriggered) {
                    tryFinalSelect(PlayerStreamsRepository.episodeStreamsState.value.groups)?.let(::selectStream)
                }
            }
            innerJob.cancel()
            if (selectedStream == null && !autoSelectTriggered) {
                finishWithoutSelection()
            }
        } else {
            timeoutElapsed = true
            if (!autoSelectTriggered && !holdForWatchedAddon) {
                tryFinalSelect(PlayerStreamsRepository.episodeStreamsState.value.groups)?.let(::selectStream)
            }
            val completed = withTimeoutOrNull(NEXT_EPISODE_HARD_TIMEOUT_MS) { autoSelectSettled.await() }
            innerJob.cancel()
            if (completed == null && !autoSelectTriggered) {
                selectedStream = tryFinalSelect(PlayerStreamsRepository.episodeStreamsState.value.groups)
                finishWithoutSelection()
            }
        }

        // A debrid result that cannot be played (expired, no longer cached, a failed resolve) moves
        // on to the next source auto selection would pick when falling back is on, the way the
        // stream screen does. Only the last failure is shown.
        val resolveRun = selectedStream?.let { stream ->
            resolveWithSourceFallback<StreamItem, DirectDebridPlayableResult>(
                first = stream,
                maxSources = if (settings.streamAutoPlayFallbackActive) settings.streamAutoPlayFallbackMaxSources else 0,
                resolve = { candidate ->
                    when (
                        val result = DirectDebridPlaybackResolver.resolveToPlayableStream(
                            candidate,
                            nextVideo.season,
                            nextVideo.episode,
                        )
                    ) {
                        is DirectDebridPlayableResult.Success -> PlayerSourceResolveAttempt.Resolved(result.stream)
                        else -> PlayerSourceResolveAttempt.Failed(result)
                    }
                },
                nextCandidate = { failed, triedKeys ->
                    nextSourceFallbackCandidate(
                        streams = PlayerStreamsRepository.episodeStreamsState.value.groups.nextEpisodeStreams(watchedAddonId),
                        settings = settings,
                        triedKeys = triedKeys,
                        failedAddonId = failed.addonId,
                        failedInfoHash = failed.p2pInfoHash,
                    )
                },
            )
        }
        resolveRun?.failure?.let { result ->
            result.toastMessage()?.let { NuvioToastController.show(it) }
            PlayerStreamsRepository.loadEpisodeStreams(
                type = type,
                parentMetaId = parentMetaId,
                videoId = nextVideo.id,
                season = nextVideo.season,
                episode = nextVideo.episode,
                forceRefresh = true,
            )
        }
        val selected = resolveRun?.resolved
        onSearchingChanged(false)
        if (selected != null) {
            onSourceNameChanged((selected.name?.takeIf { it.isNotBlank() } ?: selected.addonName).trim())
            for (i in 3 downTo 1) {
                onCountdownChanged(i)
                delay(1000)
            }
            onEpisodeStreamSelected(selected, nextVideo, resolveRun.tried)
            onNextEpisodeCardVisibleChanged(false)
            onCountdownChanged(null)
            onSourceNameChanged(null)
        } else {
            onManualSelectionRequired(nextVideo)
            onNextEpisodeCardVisibleChanged(false)
        }
    }
}

// Share the selector with preloading. A matching group must still pass the user's
// filters and the same debrid checks as the eventual automatic selection.
private fun PlayerSettingsUiState.matchPreviousGroup(
    streams: List<StreamItem>,
    group: String?,
    installed: Set<String>,
    debrid: DebridSettings,
): StreamItem? {
    if (!streamAutoPlayPreferBingeGroup || group.isNullOrBlank()) return null
    val manual = streamAutoPlayMode == StreamAutoPlayMode.MANUAL
    return StreamAutoPlaySelector.selectAutoPlayStream(
        streams = streams,
        mode = if (manual) StreamAutoPlayMode.FIRST_STREAM else streamAutoPlayMode,
        regexPattern = if (manual) "" else streamAutoPlayRegex,
        source = if (manual) StreamAutoPlaySource.ALL_SOURCES else streamAutoPlaySource,
        installedAddonNames = installed,
        selectedAddons = if (manual) emptySet() else streamAutoPlaySelectedAddons,
        selectedPlugins = if (manual) emptySet() else streamAutoPlaySelectedPlugins,
        preferredBingeGroup = group,
        preferBingeGroupInSelection = true,
        bingeGroupOnly = true,
        debridEnabled = debrid.canResolvePlayableLinks,
        activeResolverProviderId = debrid.activeResolverProviderId,
    )
}

internal fun PlayerScreenRuntime.preloadNextEpisodeSources() {
    if (nextEpisodePreloadTriggered) return
    val nextEp = nextEpisodeInfo ?: return
    if (nextEp.hasAired != true) return
    val type = contentType ?: return
    // Offline: preloading streams is a network search; retry once connectivity returns.
    if (isNetworkOffline()) return

    nextEpisodePreloadTriggered = true
    nextEpisodePreloadJob?.cancel()
    // A locally available next episode needs no speculative addon requests.
    if (usingSavedEpisodes || DownloadsRepository.findPlayableDownload(
            parentMetaId, nextEp.season, nextEp.episode, nextEp.videoId,
        ) != null
    ) return
    nextEpisodePreloadJob = scope.launch {
        val settings = playerSettingsUiState
        val group = currentStreamBingeGroup
        val previous = (activeStream?.addonId ?: activeProviderAddonId)?.takeIf {
            it.isNotBlank() && !group.isNullOrBlank() && settings.streamAutoPlayPreferBingeGroup &&
                settings.streamAutoPlayTimeoutSeconds != 0
        }
        val installed = AddonRepository.uiState.value.addons.enabledAddons().map { it.displayTitle }.toSet() +
            UsenetPlayback.autoPlayAddonNames()
        val debrid = DebridSettingsRepository.snapshot()
        PlayerStreamsRepository.loadEpisodeStreams(
            type = type,
            parentMetaId = parentMetaId,
            videoId = nextEp.videoId,
            season = nextEp.season,
            episode = nextEp.episode,
            preferredAddonId = previous,
            accepts = { streams -> settings.matchPreviousGroup(streams, group, installed, debrid) != null },
        )
    }
}

internal fun PlayerScreenRuntime.cancelNextEpisodePreload() {
    nextEpisodePreloadJob?.cancel()
    nextEpisodePreloadJob = null
    nextEpisodePreloadTriggered = false
}
