package com.nuvio.app.features.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize

import com.nuvio.app.features.downloads.PlaybackPriority
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.text.SpannableString
import android.net.Uri
import android.util.Log
import android.util.TypedValue
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.nuvio.app.core.auth.findCause
import com.nuvio.app.core.network.AppDns
import com.nuvio.app.core.network.CloudflareDns
import com.nuvio.app.features.streams.redactedForLogs
import com.nuvio.app.features.usenet.UsenetPlayback
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.StringResource
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.CaptionStyleCompat
import com.nuvio.app.features.audiosync.AudioSyncFallback
import com.nuvio.app.features.audiosync.AudioSyncSettings
import com.nuvio.app.features.audiosync.AudioSyncTaps
import com.nuvio.app.features.audiosync.MpvAudioSyncHost
import com.nuvio.app.features.autosync.AutoSyncExtractorsFactory
import com.nuvio.app.features.autosync.AutoSyncPreferencesRepository
import com.nuvio.app.features.autosync.LIBMPV_AUTOSYNC_FILE_PREFIX
import com.nuvio.app.features.autosync.rememberAutoSyncCoordinator
import com.nuvio.app.features.autosync.rememberLibmpvAutoSyncCoordinator
import com.nuvio.app.R
import com.nuvio.app.features.streams.normalizeStreamType
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import `is`.xyz.mpv.Utils
import com.nuvio.tv.libass.media.widget.AssSubtitleSurfaceView
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal val LocalMpvCueProbe = androidx.compose.runtime.staticCompositionLocalOf<((StyledSubtitleCues) -> Unit)?> { null }

private const val TAG = "NuvioPlayer"
private const val PLAYER_DIAGNOSTIC_TAG = "NuvioPlayerDiag"

private class HttpPlaybackResume {
    var configuration: PlaybackHttpConfiguration? = null
    var positionMs: Long = 0L
    var live: Boolean = false
}

private class PlaybackDiagnostics(val trace: PlaybackTraceHandle = PlaybackTraceHandle()) {
    var prepareStartedAtMs: Long = 0L
    var attempt: Int = 0
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
actual fun PlatformPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    initialPositionRequestKey: String?,
    resizeMode: PlayerResizeMode,
    playbackEngine: AndroidPlaybackEngine?,
    useNativeController: Boolean,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val playerSettings = remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState.value
    }
    val playerSourceKey = remember(sourceUrl, sourceAudioUrl, sourceHeaders, sourceResponseHeaders,
        streamType, useYoutubeChunkedPlayback, initialPositionRequestKey) {
        listOf(sourceUrl, sourceAudioUrl.orEmpty(), sanitizePlaybackHeaders(sourceHeaders),
            sanitizePlaybackResponseHeaders(sourceResponseHeaders), normalizeStreamType(streamType).orEmpty(),
            useYoutubeChunkedPlayback, initialPositionRequestKey.orEmpty())
    }
    val probe = LocalPlaybackProbe.current
    DisposableEffect(Unit) {
        PlaybackPriority.attach()
        onDispose { PlaybackPriority.detach() }
    }
    val requestedEngine = when {
        useYoutubeChunkedPlayback || sourceUrl.startsWith("rtsp:", true) -> AndroidPlaybackEngine.ExoPlayer
        sourceUrl.substringBefore(':').lowercase() in nativeMediaSchemes -> AndroidPlaybackEngine.Libmpv
        !remoteMedia(sourceUrl) && requiresManifestReader(sourceUrl, streamType) -> AndroidPlaybackEngine.ExoPlayer
        else -> playbackEngine ?: playerSettings.androidPlaybackEngine
    }
    val activeEngine by remember(playerSourceKey, requestedEngine) {
        mutableStateOf(requestedEngine.initialAndroidEngine())
    }

    when (activeEngine) {
        ResolvedAndroidPlaybackEngine.ExoPlayer -> ExoPlayerSurface(
            sourceUrl = sourceUrl,
            sourceAudioUrl = sourceAudioUrl,
            sourceHeaders = sourceHeaders,
            sourceResponseHeaders = sourceResponseHeaders,
            externalSubtitles = externalSubtitles,
            streamType = streamType,
            useYoutubeChunkedPlayback = useYoutubeChunkedPlayback,
            modifier = modifier,
            playWhenReady = playWhenReady,
            initialPositionMs = initialPositionMs,
            initialProgressFraction = initialProgressFraction,
            initialPositionRequestKey = initialPositionRequestKey,
            resizeMode = resizeMode,
            useNativeController = useNativeController,
            onInitialPositionHandled = onInitialPositionHandled,
            onControllerReady = onControllerReady,
            onSnapshot = { probe?.invoke(AndroidPlaybackEngine.ExoPlayer, it); onSnapshot(it) },
            onError = onError,
        )
        ResolvedAndroidPlaybackEngine.Libmpv -> {
            val libmpvStartPositionMs = initialPositionMs?.takeIf { it > 0L } ?: 0L
            val libmpvStartFraction = initialProgressFraction.resumeStartFraction(libmpvStartPositionMs)
            LaunchedEffect(initialPositionRequestKey) {
                initialPositionRequestKey?.let { key ->
                    onInitialPositionHandled(key, libmpvStartPositionMs > 0L || libmpvStartFraction != null)
                }
            }
            val session = rememberNativeMediaSession(sourceUrl, sourceAudioUrl, sourceHeaders, externalSubtitles, onError)
                ?: return
            LibmpvPlayerSurface(
                sourceUrl = session.video,
                sourceAudioUrl = session.audio,
                sourceHeaders = emptyMap(),
                externalSubtitles = session.tracks,
                session = session,
                startPositionMs = libmpvStartPositionMs,
                startFraction = libmpvStartFraction,
                modifier = modifier,
                playWhenReady = playWhenReady,
                resizeMode = resizeMode,
                videoOutput = playerSettings.androidLibmpvVideoOutput,
                hardwareDecodingEnabled = playerSettings.androidLibmpvHardwareDecodingEnabled && !LocalSoftwareRecovery.current,
                yuv420pEnabled = playerSettings.androidLibmpvYuv420pEnabled,
                preferredSubtitleLanguage = playerSettings.preferredSubtitleLanguage,
                onControllerReady = onControllerReady,
                onSnapshot = { probe?.invoke(AndroidPlaybackEngine.Libmpv, it); onSnapshot(it) },
                onError = onError,
            )
        }
    }
}

private enum class ResolvedAndroidPlaybackEngine {
    ExoPlayer,
    Libmpv,
}

private fun AndroidPlaybackEngine.initialAndroidEngine(): ResolvedAndroidPlaybackEngine =
    when (this) {
        AndroidPlaybackEngine.Auto,
        AndroidPlaybackEngine.ExoPlayer -> ResolvedAndroidPlaybackEngine.ExoPlayer
        AndroidPlaybackEngine.Libmpv -> ResolvedAndroidPlaybackEngine.Libmpv
    }

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun ExoPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    initialPositionRequestKey: String?,
    resizeMode: PlayerResizeMode,
    useNativeController: Boolean,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSnapshot = rememberUpdatedState(onSnapshot)
    val latestOnError = rememberUpdatedState(onError)
    val latestOnInitialPositionHandled = rememberUpdatedState(onInitialPositionHandled)
    val latestPlayWhenReady = rememberUpdatedState(playWhenReady)
    val coroutineScope = rememberCoroutineScope()

    val playerSettings = remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState.value
    }

    val sanitizedSourceHeaders = remember(sourceHeaders) {
        sanitizePlaybackHeaders(sourceHeaders)
    }
    val sanitizedSourceResponseHeaders = remember(sourceResponseHeaders) {
        sanitizePlaybackResponseHeaders(sourceResponseHeaders)
    }
    val normalizedStreamType = remember(streamType) {
        normalizeStreamType(streamType)
    }
    val useLibass = playerSettings.useLibass
    val libassRenderMode = playerSettings.libassRenderMode
    val playerSourceKey = listOf(
        sourceUrl,
        sourceAudioUrl.orEmpty(),
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        normalizedStreamType.orEmpty(),
        useYoutubeChunkedPlayback,
        initialPositionRequestKey.orEmpty(),
    )
    val httpConfiguration = PlaybackHttpPolicy.state.collectAsState().value
    val liveChannel = LocalLivePlaybackChannel.current
    val meter = liveChannel?.usage
    val httpScope = remember(playerSourceKey, httpConfiguration, meter) {
        PlaybackHttpScope(httpConfiguration).apply { usage = meter }
    }
    DisposableEffect(httpScope) { onDispose { httpScope.close() } }
    LaunchedEffect(httpScope) {
        PlaybackHttpPolicy.state.first { it != httpConfiguration }
        httpScope.close()
    }
    // The media can keep its position if the request factory is replaced during playback.
    val httpResume = remember(playerSourceKey) { HttpPlaybackResume() }
    var resumeAfterPolicyChange by remember(httpScope) {
        val changed = httpResume.configuration?.let { it != httpConfiguration } == true
        mutableStateOf(if (changed && !httpResume.live) httpResume.positionMs.takeIf { it > 0L } else null)
    }
    var pendingHttpConsent by remember(httpScope) { mutableStateOf<Pair<MediaTransportFailure, () -> Unit>?>(null) }
    // Tracks whether an ASS track was actively selected and video effects need activation.
    // When this flips to true, the player remember key changes and player rebuilds with effects.
    var videoEffectsNeeded by remember(playerSourceKey) { mutableStateOf(false) }
    val playbackDiagnostics = remember(playerSourceKey) { PlaybackDiagnostics() }
    DisposableEffect(playbackDiagnostics) {
        onDispose { playbackDiagnostics.trace.finish() }
    }
    LaunchedEffect(playbackDiagnostics) {
        var last = AppDns.networkChanges.value
        AppDns.networkChanges.collect { generation ->
            if (generation != last) playbackDiagnostics.trace.record(PlaybackTraceEvent.NETWORK)
            last = generation
        }
    }
    var subtitleDelayMs by remember(playerSourceKey) { mutableStateOf(0) }
    var selectedExternalSubtitleMimeType by remember(playerSourceKey) { mutableStateOf<String?>(null) }
    // Addon subtitle attached by media reload. A player rebuild (libass VIDEO_EFFECT) prepares
    // resolvedMediaItem again, so it must carry this subtitle or the selection is lost.
    var attachedAddonSubtitleConfig by remember(playerSourceKey) {
        mutableStateOf<MediaItem.SubtitleConfiguration?>(null)
    }
    val latestSubtitleDelayMs = rememberUpdatedState(subtitleDelayMs)
    // Read by the loading and playback threads; outlives player rebuilds of the same surface.
    val audioDelayUs = remember { AtomicLong(0L) }
    // Read by the playback thread's audio sink; every rebuilt player picks up the current gain.
    val audioAmplificationDb = remember { AtomicInteger(AUDIO_AMPLIFICATION_MIN_DB) }
    val centerMixLevelDb = remember { AtomicInteger(0) }
    // Starts at the saved level so the first audio of the session already has it.
    val nightMode = remember { AtomicReference(playerSettings.nightMode) }
    // The current player's FFmpeg audio renderer, for center mix changes during playback.
    val ffmpegAudioRenderer = remember { AtomicReference<FfmpegAudioRenderer?>(null) }
    val latestExternalSubtitleMimeType = rememberUpdatedState(selectedExternalSubtitleMimeType)
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var videoAspectRatio by remember(playerSourceKey) { mutableStateOf(0f) }
    val latestVideoAspectRatio = rememberUpdatedState(videoAspectRatio)
    var currentSubtitleStyle by remember { mutableStateOf(SubtitleStyleState.DEFAULT) }
    val subtitlePresenter = remember(playerSourceKey) { SubtitleCuePresenter { currentSubtitleStyle } }
    var sidecarControllerRef by remember { mutableStateOf<SidecarSubtitleController?>(null) }
    val subtitleStyleGuard = remember { SubtitleStyleGuard() }
    var decoderPriorityOverride by remember(playerSourceKey) { mutableStateOf<Int?>(null) }
    var fallbackStartPositionMs by remember(playerSourceKey) { mutableStateOf<Long?>(null) }
    var playbackResumeGeneration by remember(playerSourceKey) { mutableStateOf(0) }
    val openingAllowed = rememberUpdatedState(LocalOpeningAllowed.current)
    val opening = remember(playerSourceKey, httpConfiguration.revision) {
        OpeningMonitor(playerSettings.streamAutoPlayFallbackStartupTimeoutSeconds)
    }
    val fractionResume = remember(playerSourceKey) {
        FractionResumeHold(initialProgressFraction.resumeStartFraction(initialPositionMs ?: 0L))
    }
    val stallSession = remember(playerSourceKey) { PlaybackReopenSession(initialPositionMs) }
    val liveRecovery = remember(playerSourceKey) { Media3LiveRecovery() }
    val vodContinuity = remember(playerSourceKey) { VodPlaybackContinuity() }
    val retryAfter = remember(playerSourceKey) { MediaRetryAfter() }
    val effectiveDecoderPriority = decoderPriorityOverride ?: playerSettings.decoderPriority

    var resolvedMediaItem by remember(playerSourceKey, externalSubtitles) {
        mutableStateOf(
            playbackMediaItemFromUrl(
                url = sourceUrl,
                responseHeaders = sanitizedSourceResponseHeaders,
                streamType = normalizedStreamType,
            ).buildUpon()
                .setMediaId(sourceUrl)
                .apply {
                    val subtitleConfigs = startupSubtitleConfigurations(externalSubtitles)
                    if (subtitleConfigs.isNotEmpty()) {
                        setSubtitleConfigurations(subtitleConfigs)
                    }
                }
                .build(),
        )
    }
    val isLocalFileSource = remember(resolvedMediaItem) {
        resolvedMediaItem.isLocalFileSource()
    }

    val extractorsFactory = remember(sourceUrl) {
        DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)
            .setTsExtractorTimestampSearchBytes(1500 * TsExtractor.TS_PACKET_SIZE)
            .let { factory -> // AutoSync hook: no observation while disabled.
                AutoSyncPreferencesRepository.ensureLoaded()
                if (AutoSyncPreferencesRepository.preferredSubtitleAutoSyncOnStart.value) {
                    AudioSyncFallback.initialize(context)
                    val audioDelegate = if (AudioSyncSettings.fallbackEnabled.value) {
                        AudioSyncTaps.wrapExtractors(factory, sourceUrl)
                    } else {
                        factory
                    }
                    AutoSyncExtractorsFactory(audioDelegate, sourceUrl)
                } else factory
            }
    }
    val effectiveMimeType = resolvedMediaItem.localConfiguration?.mimeType
    // Independent progressive reads only. Never reuse an old validator after changing items.
    val progressive = remember(playerSourceKey, httpScope, effectiveMimeType, playerSettings.vodCacheEnabled) {
        if (!playerSettings.vodCacheEnabled && !useYoutubeChunkedPlayback && sourceAudioUrl.isNullOrBlank() &&
            !isLanPlaybackSource(sourceUrl) && !isLoopbackPlaybackSource(sourceUrl) &&
            effectiveMimeType !in setOf(MimeTypes.APPLICATION_M3U8, MimeTypes.APPLICATION_MPD, MimeTypes.APPLICATION_SS)
        ) ProgressiveRangeCheck.forSource(sourceUrl) else null
    }
    val scenes = remember(httpScope, liveChannel) { HlsSceneWindow() }
    val dataSourceFactory = remember(
        context, scenes,
        progressive,
        effectiveMimeType,
        httpScope,
        sourceUrl,
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        useYoutubeChunkedPlayback,
        externalSubtitles,
        normalizedStreamType,
        playerSettings.vodCacheEnabled,
        playerSettings.vodCacheSizeMode,
        playerSettings.vodCacheSizeMb,
    ) {
        val loopbackSource = isLoopbackPlaybackSource(sourceUrl)
        val upstream = PlatformPlaybackDataSourceFactory.create(
            context = context,
            defaultRequestHeaders = sanitizedSourceHeaders,
            defaultResponseHeaders = sanitizedSourceResponseHeaders,
            useYoutubeChunkedPlayback = useYoutubeChunkedPlayback,
            useLongReadTimeout = loopbackSource,
            adaptive = effectiveMimeType == MimeTypes.APPLICATION_M3U8 || effectiveMimeType == MimeTypes.APPLICATION_MPD,
            progressive = progressive,
            sourceUrl = sourceUrl,
            eventListenerFactory = okhttp3.EventListener.Factory { playbackDiagnostics.trace.listener() },
            externalSubtitles = externalSubtitles,
            httpScope = httpScope,
        )
        val mimeType = effectiveMimeType
        val adaptive = mimeType == MimeTypes.APPLICATION_M3U8 ||
            mimeType == MimeTypes.APPLICATION_MPD ||
            mimeType == MimeTypes.APPLICATION_SS
        // A torrent response that closes early would be stored as the whole file.
        // The next open past that length then fails before the stream can resume.
        if (loopbackSource && playerSettings.vodCacheEnabled && !useYoutubeChunkedPlayback && !adaptive) {
            Log.i(TAG, "Skipping VOD cache for loopback playback")
        }
        val media = if (
            !useVodCacheForSource(
                vodCacheEnabled = playerSettings.vodCacheEnabled && cacheableProgressiveSource(sourceUrl, mimeType),
                youtubeChunked = useYoutubeChunkedPlayback,
                adaptive = adaptive,
                loopback = loopbackSource,
            )
        ) {
            // upstream ends in a DefaultDataSource, which opens the data: init segment this may add.
            if (mimeType == MimeTypes.APPLICATION_M3U8) HlsParameterSetInitDataSource.Factory(upstream) else upstream
        } else {
            VodCache.wrap(
                context = context,
                upstream = upstream,
                url = sourceUrl,
                enabled = true,
                sizeMode = playerSettings.vodCacheSizeMode,
                sizeMb = playerSettings.vodCacheSizeMb,
            )
        }
        SubtitleRoutingDataSourceFactory(
            media = if (liveChannel != null && !loopbackSource) scenes.wrap(media) else media,
            subtitles = subtitleDataSourceFactory(context, externalSubtitles, sourceUrl, httpScope),
        )
    }

    fun ExoPlayer.setPlaybackMediaItem(videoMediaItem: MediaItem, startPositionMs: Long? = null) {
        if (sourceUrl.startsWith("rtsp://", true) && isLoopbackPlaybackSource(sourceUrl) && sourceAudioUrl.isNullOrBlank()) {
            // Loopback relays expose a single control socket. Keep remote RTSP's UDP/TCP negotiation.
            val source = androidx.media3.exoplayer.rtsp.RtspMediaSource.Factory()
                .setForceUseRtpTcp(true).createMediaSource(videoMediaItem)
            setMediaSource(AudioDelayMediaSource(source, audioDelayUs::get))
        } else if (!sourceAudioUrl.isNullOrBlank()) {
            // Keep libass parsing for addon ASS subtitles, like sources the player builds itself.
            val mediaSourceFactory = getAssMediaSourceFactoryCompat()
                ?: DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
            mediaSourceFactory.setLoadErrorHandlingPolicy(retryAfter)
            val videoSource = mediaSourceFactory.createMediaSource(videoMediaItem)
            val audioSource = mediaSourceFactory.createMediaSource(playbackMediaItemFromUrl(sourceAudioUrl))
            val mergedSource = AudioDelayMediaSource(MergingMediaSource(videoSource, audioSource), audioDelayUs::get)
            if (startPositionMs != null) {
                setMediaSource(mergedSource, startPositionMs.coerceAtLeast(0L))
            } else {
                setMediaSource(mergedSource)
            }
        } else if (startPositionMs != null) {
            setMediaItem(videoMediaItem, startPositionMs.coerceAtLeast(0L))
        } else {
            setMediaItem(videoMediaItem)
        }
    }

    // A dynamic DASH source can still deliver a fatal refresh error while the
    // replacement is being prepared. Retire its entire loader/listener generation.
    var dashGeneration by remember(playerSourceKey) { mutableStateOf(0) }
    var dashPlayIntent by remember(playerSourceKey) { mutableStateOf<Boolean?>(null) }
    val generation = dashGeneration
    var alternateHevc by remember(playerSourceKey) { mutableStateOf<String?>(null) }
    val codecSelector = LocalVideoCodecs.current
    val hevc = remember(playerSourceKey, httpScope, generation, alternateHevc, effectiveDecoderPriority,
        videoEffectsNeeded, codecSelector) { HevcRecovery(codecSelector, alternateHevc) }
    val exoPlayer = remember(
        hevc,
        generation,
        effectiveMimeType,
        httpScope,
        sourceUrl,
        sourceAudioUrl,
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        normalizedStreamType,
        useYoutubeChunkedPlayback,
        effectiveDecoderPriority,
        initialPositionRequestKey,
        playerSettings.exoNativeMemoryEnabled,
        playerSettings.bufferEngineEnabled,
        playerSettings.minBufferMs,
        playerSettings.maxBufferMs,
        playerSettings.bufferForPlaybackMs,
        playerSettings.bufferForPlaybackAfterRebufferMs,
        playerSettings.backBufferDurationMs,
        playerSettings.targetBufferSizeMb,
        videoEffectsNeeded,
    ) {
        applyExoPlayerNativeMemory(playerSettings.exoNativeMemoryEnabled)
        // Bluetooth headphones and speakers are stereo: decode audio with FFmpeg and mix surround
        // down to a clean 2.0, so dialogue keeps its level against music and effects.
        val bluetoothOutput = context.isMediaOutputBluetooth()
        val audioDownmix = when {
            bluetoothOutput -> FfmpegAudioDownmix(
                channels = AudioOutputChannels.CHANNELS_2_0,
                normalize = !playerSettings.maintainOriginalAudioOnDownmix,
            )
            playerSettings.effectiveDownmixEnabled -> FfmpegAudioDownmix(
                channels = playerSettings.audioOutputChannels,
                normalize = !playerSettings.maintainOriginalAudioOnDownmix,
            )
            else -> null
        }
        Log.i(TAG, "Audio downmix: ${audioDownmix?.channels?.settingValue ?: "off"} (bluetooth=$bluetoothOutput)")
        val renderersFactory = SubtitleOffsetRenderersFactory(
            context = context,
            subtitleDelayUsProvider = { latestSubtitleDelayMs.value.toLong() * 1_000L },
            audioDelayUsProvider = audioDelayUs::get,
            audioAmplificationDbProvider = audioAmplificationDb::get,
            nightModeProvider = nightMode::get,
            audioDownmix = audioDownmix,
            preferAppAudioDecoder = bluetoothOutput,
            centerMixLevelDbProvider = centerMixLevelDb::get,
            onFfmpegAudioRenderer = ffmpegAudioRenderer::set,
            shouldNormalizeCuePositionProvider = {
                latestExternalSubtitleMimeType.value == MimeTypes.TEXT_VTT
            },
            shouldStripSdhProvider = { currentSubtitleStyle.stripSdh },
            presentCues = { cues ->
                val format = playerViewRef?.player?.currentTracks?.groups
                    ?.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
                    ?.getTrackFormat(0)
                if (sidecarControllerRef?.isSidecarActive() == true) emptyList()
                else subtitlePresenter.present(cues, format?.sampleMimeType != MimeTypes.TEXT_SSA && format?.codecs != MimeTypes.TEXT_SSA)
            },
            videoBoundsFractionProvider = {
                playerViewRef?.videoBoundsFraction(latestVideoAspectRatio.value)
            },
        )
            .setMediaCodecSelector(hevc)
            .setExtensionRendererMode(effectiveDecoderPriority)
            .setEnableDecoderFallback(true)
            .setMapDV7ToHevc(playerSettings.mapDV7ToHevc)

        val trackSelector = DefaultTrackSelector(context).apply {
            var parameters = buildUponParameters()
                .setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true)
            if (playerSettings.tunnelingEnabled) {
                parameters = parameters.setTunnelingEnabled(true)
            }
            val captioningManager = context.getSystemService(Context.CAPTIONING_SERVICE)
                as? android.view.accessibility.CaptioningManager
            if (captioningManager != null) {
                if (!runCatching { captioningManager.isEnabled }.getOrDefault(false)) {
                    parameters = parameters.setIgnoredTextSelectionFlags(
                        parameters.build().ignoredTextSelectionFlags or C.SELECTION_FLAG_DEFAULT
                    )
                }
                runCatching { captioningManager.locale }.getOrNull()?.let { locale ->
                    parameters = parameters.setPreferredTextLanguage(locale.isO3Language)
                }
            }
            if (playerSettings.subtitleStyle.useForcedSubtitles) {
                parameters = parameters.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                parameters = parameters.setIgnoredTextSelectionFlags(
                    parameters.build().ignoredTextSelectionFlags or C.SELECTION_FLAG_FORCED
                )
            }
            setParameters(parameters)
        }

        val loadControl = NuvioExoPlayerPerformanceHelper.buildLoadControl(
            context,
            PlaybackBufferSettings(
                enabled = playerSettings.bufferEngineEnabled,
                minBufferMs = playerSettings.minBufferMs,
                maxBufferMs = playerSettings.maxBufferMs,
                bufferForPlaybackMs = playerSettings.bufferForPlaybackMs,
                bufferForPlaybackAfterRebufferMs = playerSettings.bufferForPlaybackAfterRebufferMs,
                backBufferDurationMs = playerSettings.backBufferDurationMs,
                targetBufferSizeMb = playerSettings.targetBufferSizeMb,
            ),
            localFileSource = isLocalFileSource,
        )

        // Audio focus is handled by PlayerAudioFocus, so a denied request (e.g. during a call)
        // doesn't stop playback.
        val playerBuilder = ExoPlayer.Builder(context)
            .setAudioAttributes(playbackAudioAttributes, false)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)

        val player = if (useLibass) {
            // Set render scale before building the player
            val scaleValue = when (playerSettings.libassRenderScale) {
                "THREE_QUARTER" -> 0.75f
                "HALF" -> 0.5f
                "THIRD" -> 0.33f
                "QUARTER" -> 0.25f
                else -> 1.0f
            }
            com.nuvio.tv.libass.media.AssHandler.setRenderScale(scaleValue)
            playerBuilder.buildWithAssSupportCompat(
                context = context,
                dataSourceFactory = dataSourceFactory,
                extractorsFactory = extractorsFactory,
                renderersFactory = renderersFactory,
                audioDelayUsProvider = audioDelayUs::get,
                scenes = scenes,
            ).also { builtPlayer ->
                builtPlayer.getAssHandlerCompat()?.applyAssFontScaleCompat(
                    playerSettings.assSubtitleStyle.assScale.toFloat(),
                )
                // Apply video effects only when ASS track was detected as selected.
                // On first init videoEffectsNeeded is false. When onTracksChanged
                // detects a selected ASS track, it flips to true which triggers a
                // player rebuild via the remember key.
                if (videoEffectsNeeded) {
                    val effectiveMode = if (playerSettings.tunnelingEnabled) "OVERLAY" else playerSettings.libassRenderMode
                    if (effectiveMode != "OVERLAY") {
                        builtPlayer.getAssHandlerCompat()?.let { handler ->
                            builtPlayer.setVideoEffects(
                                listOf(com.nuvio.tv.libass.media.effect.AssVideoEffectAsync(handler))
                            )
                        }
                    }
                }
            }
        } else {
            val mediaSourceFactory = DefaultMediaSourceFactory(
                dataSourceFactory,
                extractorsFactory,
            ).setLoadErrorHandlingPolicy(retryAfter)

            playerBuilder
                .setRenderersFactory(renderersFactory)
                .setMediaSourceFactory(AudioDelayMediaSourceFactory(mediaSourceFactory, audioDelayUs::get, scenes))
                .build()
        }

        player.getAssMediaSourceFactoryCompat()?.setLoadErrorHandlingPolicy(retryAfter)
        player.applySubtitleTrackPreferences(
            preferredLanguage = playerSettings.preferredSubtitleLanguage,
            useForcedSubtitles = playerSettings.subtitleStyle.useForcedSubtitles,
            autoSelectionApplied = false,
            hasActiveSubtitle = false,
            useCustomSubtitles = false,
        )
        player
    }

    val nowPlayingController = remember(context, exoPlayer) {
        AndroidPlayerNowPlayingController(
            context = context,
            controls = AndroidPlayerNowPlayingController.PlaybackControls(
                play = {
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                },
                pause = exoPlayer::pause,
                seekTo = { positionMs -> exoPlayer.seekTo(positionMs.coerceAtLeast(0L)) },
                seekBy = { offsetMs ->
                    exoPlayer.seekTo((exoPlayer.currentPosition + offsetMs).coerceAtLeast(0L))
                },
            ),
        )
    }

    val liveTrace = remember(exoPlayer, liveChannel) { LivePlaybackTrace.Handle(liveChannel) }
    val loads = remember(exoPlayer) { LiveLoadTracker() }
    val manifestActions = LocalLiveManifestActions.current
    val manifest = manifestActions?.session ?: remember(playerSourceKey) { LiveManifestSession() }
    val waitingForRenewal = remember(exoPlayer) { mutableStateOf(false) }
    val endedRepair = remember(exoPlayer) { mutableStateOf(false) }
    fun currentSession() = generation == dashGeneration && httpScope.isCurrent && (liveChannel == null ||
        liveChannel.profileId == com.nuvio.app.features.profiles.ProfileRepository.activeProfileId)

    val playlistRecovery = remember(exoPlayer, manifestActions) {
        LivePlaylistRecovery(exoPlayer, manifestActions, liveTrace, retryAfter) {
            currentSession() && retryAfter.remainingMs() == 0L && !waitingForRenewal.value && !endedRepair.value
        }
    }

    val handoff = remember(exoPlayer) { liveChannel?.pending }
    DisposableEffect(playlistRecovery) {
        val capture = { exoPlayer.captureHandoff(playlistRecovery.manual, scenes) }
        liveChannel?.capture = capture
        onDispose { if (liveChannel?.capture === capture) liveChannel.capture = null }
    }

    fun manifestFailure(renew: Boolean) {
        if (!currentSession() || waitingForRenewal.value || endedRepair.value) return
        waitingForRenewal.value = renew
        endedRepair.value = !renew
        if (manifestActions != null) manifestActions.failure(renew)
        else latestOnError.value(runBlocking { getString(Res.string.player_error_live_interrupted) })
    }

    DisposableEffect(liveTrace) { onDispose { liveTrace.detach() } }

    fun supervisedVod() = liveChannel != null && (sourceUrl.startsWith("https://") || sourceUrl.startsWith("http://")) &&
        !isLoopbackPlaybackSource(sourceUrl) && !isLanPlaybackSource(sourceUrl) && !useYoutubeChunkedPlayback &&
        !exoPlayer.isCurrentMediaItemLive && !exoPlayer.isCurrentMediaItemDynamic &&
        (exoPlayer.playbackState == Player.STATE_BUFFERING ||
            exoPlayer.playbackState == Player.STATE_READY && exoPlayer.videoFormat != null)

    fun dispatchExoPlayerSnapshot() {
        if (!currentSession()) return
        val raw = liveRecovery.snapshot(exoPlayer, exoPlayer.snapshot(), vodContinuity)
            .withFractionResumeHold(fractionResume)
        val snapshot = if (supervisedVod() && opening.action != OpeningMonitor.Action.Confirmed) {
            raw.copy(
                supervisingOpening = true,
                openingStalled = opening.action == OpeningMonitor.Action.Ask || opening.action == OpeningMonitor.Action.Fallback,
                openingFallback = opening.action == OpeningMonitor.Action.Fallback,
            )
        } else raw
        httpResume.configuration = httpConfiguration
        httpResume.positionMs = snapshot.positionMs
        httpResume.live = snapshot.isLive
        liveTrace.snapshot(
            live = exoPlayer.isCurrentMediaItemLive,
            position = snapshot.positionMs,
            ahead = (snapshot.bufferedPositionMs - snapshot.positionMs).coerceAtLeast(0L),
            playing = snapshot.isPlaying,
            playWhenReady = exoPlayer.playWhenReady,
            buffering = snapshot.isLoading,
            ended = exoPlayer.playbackState == Player.STATE_ENDED,
            videoFrames = exoPlayer.videoDecoderCounters?.renderedOutputBufferCount,
            audioBuffers = exoPlayer.audioDecoderCounters?.renderedOutputBufferCount,
        )
        val live = exoPlayer.isCurrentMediaItemLive && exoPlayer.isCurrentMediaItemDynamic
        loads.observe(live, exoPlayer.playbackState == Player.STATE_READY)
        val trackingManifest = manifest.tracking
        if (live && loads.established && !waitingForRenewal.value && !endedRepair.value &&
            manifest.observe(liveRecovery.positionOnTimeline(exoPlayer), exoPlayer.isPlaying,
                !exoPlayer.playWhenReady && exoPlayer.playbackState == Player.STATE_READY)
        ) {
            liveTrace.event(LiveTraceEvent.ManifestReady, detail = manifest.elapsedMs.toInt())
        }
        if (trackingManifest && !manifest.tracking) liveTrace.event(LiveTraceEvent.StableProgress)
        stallSession.observe(snapshot.positionMs, snapshot.isPlaying && !snapshot.isLive)
        latestOnSnapshot.value(snapshot)
        nowPlayingController.syncPlayback(snapshot)
    }

    DisposableEffect(nowPlayingController) {
        onDispose { nowPlayingController.release() }
    }

    val audioFocus = remember(context, exoPlayer) {
        PlayerAudioFocus(
            context = context,
            playWhenReady = { exoPlayer.playWhenReady },
            pause = exoPlayer::pause,
            resume = exoPlayer::play,
        )
    }

    DisposableEffect(audioFocus) {
        onDispose { audioFocus.abandon() }
    }

    fun releaseFractionResumeHold() {
        if (!fractionResume.isHolding || !currentSession()) return
        fractionResume.fraction = null
        exoPlayer.playWhenReady = latestPlayWhenReady.value &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        dispatchExoPlayerSnapshot()
    }

    LaunchedEffect(exoPlayer, resolvedMediaItem, initialPositionRequestKey, playbackResumeGeneration) {
        stallSession.resetStallTimer()
        opening.interrupt()
        val mediaItem = attachedAddonSubtitleConfig?.let { config ->
            resolvedMediaItem.buildUpon().setSubtitleConfigurations(listOf(config)).build()
        } ?: resolvedMediaItem
        val startPositionOverride = fallbackStartPositionMs ?: resumeAfterPolicyChange
        val requestedStartPositionMs = if (handoff != null && liveChannel?.pending === handoff ||
            manifest.active && generation > 0) null
            else stallSession.prepareStartPositionMs(startPositionOverride)
        resumeAfterPolicyChange = null
        loads.beginAttempt()
        liveTrace.prepare()
        playbackDiagnostics.trace.start("Media3", liveChannel, sourceUrl)
        playbackDiagnostics.attempt += 1
        playbackDiagnostics.prepareStartedAtMs = SystemClock.elapsedRealtime()
        Log.i(
            PLAYER_DIAGNOSTIC_TAG,
            "prepare begin attempt=${playbackDiagnostics.attempt} " +
                "source=${diagnosticPlaybackSource(sourceUrl)} audioSource=${!sourceAudioUrl.isNullOrBlank()} " +
                "mime=${mediaItem.localConfiguration?.mimeType ?: "auto"} " +
                "startPositionMs=${requestedStartPositionMs ?: 0L}",
        )
        // A Usenet engine link's startup is timed from here to its first frame.
        UsenetPlayback.markStartup(sourceUrl, "prepare")
        exoPlayer.setPlaybackMediaItem(mediaItem, requestedStartPositionMs)
        if (!stallSession.isReopening(fallbackStartPositionMs)) {
            initialPositionRequestKey?.let { key ->
                latestOnInitialPositionHandled.value(
                    key,
                    requestedStartPositionMs != null || fractionResume.isHolding,
                )
            }
        }
        if (fractionResume.isHolding) {
            fractionResume.seekIssued = false
            exoPlayer.playWhenReady = false
        }
        exoPlayer.prepare()
    }

    val pendingSubtitleTrackIndex = remember(playerSourceKey) { mutableListOf<Int>() }
    val pendingAudioTrackSelection = remember(playerSourceKey) { mutableListOf<TrackSelectionSnapshot>() }
    val pendingRecoverySubtitle = remember(playerSourceKey) { mutableListOf<TrackSelectionSnapshot>() }
    var subtitleSelectionJob by remember { mutableStateOf<Job?>(null) }
    val isInPip = rememberIsInPictureInPicture()
    // Player size outside PiP, so PiP subtitles keep the full-screen size relative to the video.
    var playerSizeOutsidePip by remember { mutableStateOf(IntSize.Zero) }
    val pipVideoHeightPx by rememberUpdatedState(
        if (isInPip) displayedVideoHeightPx(playerSizeOutsidePip, exoPlayer.videoSize) ?: 0f else null,
    )

    val sidecarController = remember(exoPlayer, coroutineScope) {
        SidecarSubtitleController(
            scope = coroutineScope,
            getPlayer = { exoPlayer },
            getSubtitleDelayMs = { latestSubtitleDelayMs.value },
            getAudioDelayUs = audioDelayUs::get,
            presentCues = { cues -> subtitlePresenter.present(cues, sidecarControllerRef?.subtitleMimeType != MimeTypes.TEXT_SSA) },
        ).also { sidecarControllerRef = it }
    }

    val autoSyncCoordinator = rememberAutoSyncCoordinator( // AutoSync hook
        scope = coroutineScope,
        player = exoPlayer,
        sidecar = sidecarController,
        playerSourceKey = playerSourceKey,
        sourceUrl = sourceUrl,
        sourceHeaders = sanitizedSourceHeaders,
        externalSubtitles = externalSubtitles,
        useLibass = useLibass,
        preferredSubtitleLanguage = playerSettings.preferredSubtitleLanguage,
        onMimeTypeSelected = { selectedExternalSubtitleMimeType = it },
        onSubtitleDelayChanged = { subtitleDelayMs = it },
    )

    fun syncPlayerViewKeepScreenOn() {
        playerViewRef?.keepScreenOn = exoPlayer.shouldKeepPlayerScreenOn()
    }

    fun preserveAudioSelectionForReload(reason: String) {
        // Without tracks yet, a selection still waiting from the previous reload is the one to keep.
        val selection = exoPlayer.captureSelectedTrack(C.TRACK_TYPE_AUDIO) ?: return
        pendingAudioTrackSelection.clear()
        pendingAudioTrackSelection.add(selection)
        Log.d(TAG, "$reason: preserving audio track index=${selection.index} id=${selection.id}")
    }

    fun recordExoEvent(event: PlaybackTraceEvent) {
        playbackDiagnostics.trace.record(
            event,
            exoPlayer.currentPosition,
            exoPlayer.bufferedPosition - exoPlayer.currentPosition,
            detail = if (event == PlaybackTraceEvent.FIRST_FRAME) {
                if (exoPlayer.isCurrentMediaItemLive) "Ao vivo" else "Sob demanda"
            } else null,
        )
    }

    fun repairManifest(status: Int) {
        if (!currentSession() || waitingForRenewal.value || endedRepair.value) return
        // Rebuild from the channel entry and keep attached subtitles. The adaptive
        // data source bypasses the VOD cache. Media3 chooses the current live edge.
        when (manifest.next()) {
            LiveManifestSession.Step.Reload -> {
                liveTrace.event(LiveTraceEvent.ManifestReload, code = status)
                preserveAudioSelectionForReload("Live recovery")
                pendingRecoverySubtitle.clear()
                exoPlayer.captureSelectedTrack(C.TRACK_TYPE_TEXT)?.let { pendingRecoverySubtitle.add(it) }
                liveRecovery.resetWatchdog()
                if (effectiveMimeType == MimeTypes.APPLICATION_MPD) {
                    // The new player's normal prepare effect uses the original signed
                    // MediaItem and the current subtitle configuration at the live edge.
                    dashPlayIntent = exoPlayer.playWhenReady
                    dashGeneration++
                    recordExoEvent(PlaybackTraceEvent.RECOVERY)
                    latestOnError.value(null)
                    return
                }
                val entry = exoPlayer.currentMediaItem ?: resolvedMediaItem
                loads.beginAttempt()
                liveTrace.prepare()
                playbackDiagnostics.attempt++
                playbackDiagnostics.prepareStartedAtMs = SystemClock.elapsedRealtime()
                recordExoEvent(PlaybackTraceEvent.RECOVERY)
                latestOnError.value(null)
                exoPlayer.setPlaybackMediaItem(entry)
                exoPlayer.prepare()
            }
            LiveManifestSession.Step.Renew -> {
                liveTrace.event(LiveTraceEvent.ManifestRenew, code = status)
                manifestFailure(true)
            }
            LiveManifestSession.Step.Stop -> {
                liveTrace.event(LiveTraceEvent.ManifestLimit)
                manifestFailure(false)
            }
        }
    }

    fun reopenStalledSource(reason: String) {
        recordExoEvent(PlaybackTraceEvent.RECOVERY)
        liveTrace.event(LiveTraceEvent.Recovery)
        preserveAudioSelectionForReload(reason)
        pendingRecoverySubtitle.clear()
        exoPlayer.captureSelectedTrack(C.TRACK_TYPE_TEXT)?.let(pendingRecoverySubtitle::add)
        playbackResumeGeneration++
        latestOnError.value(null)
    }

    fun handlePlaybackHttpFailure(failure: MediaTransportException, resume: () -> Unit) {
        if (!httpScope.isCurrent || failure.reason == MediaTransportFailure.Revoked) return
        recordExoEvent(PlaybackTraceEvent.ERROR)
        if (failure.requiresConsent) {
            if (httpScope.canAsk && pendingHttpConsent == null) pendingHttpConsent = failure.reason to resume
        } else {
            latestOnError.value(runBlocking { getString(failure.reason.label()) })
        }
    }

    fun retryAfterHttpConsent() {
        if (exoPlayer.playerError != null) {
            exoPlayer.prepare()
        } else {
            if (!exoPlayer.isCurrentMediaItemLive) {
                fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            }
            preserveAudioSelectionForReload("HTTP consent")
            pendingRecoverySubtitle.clear()
            exoPlayer.captureSelectedTrack(C.TRACK_TYPE_TEXT)?.let(pendingRecoverySubtitle::add)
            playbackResumeGeneration++
        }
    }

    fun loadAddonSidecar(url: String, headers: Map<String, String>): Boolean =
        sidecarController.startSidecarAddonSubtitle(url, headers, useLibass, rawBodyLoader = {
            try {
                PlayerPlaybackNetworking.loadSubtitle(url, headers, sourceUrl, httpScope)
            } catch (failure: MediaTransportException) {
                handlePlaybackHttpFailure(failure) { loadAddonSidecar(url, headers) }
                throw failure
            }
        })

    DisposableEffect(exoPlayer) {
        var mimeProbeJob: Job? = null
        var networkRepairJob: Job? = null
        var failureJob: Job? = null
        PlayerPictureInPictureManager.registerPausePlaybackCallback {
            exoPlayer.pause()
        }
        PlayerPictureInPictureManager.registerTogglePlaybackCallback {
            if (exoPlayer.playWhenReady) {
                exoPlayer.pause()
            } else {
                if (exoPlayer.playbackState == androidx.media3.common.Player.STATE_ENDED) {
                    exoPlayer.seekTo(0L)
                }
                exoPlayer.play()
            }
        }

        fun reportPlayerError(error: PlaybackException) {
            val renderer = error as? androidx.media3.exoplayer.ExoPlaybackException
            val format = renderer?.rendererFormat
            val codec = format?.codecs?.takeIf { it.matches(Regex("(hvc1|hev1|avc1|av01|vp09)[.][A-Za-z0-9.]{1,42}")) }
            val plan = if (renderer != null && format != null && error.isDecoderFailure())
                hevc.failure(format, error, renderer.rendererFormatSupport, playerSettings.tunnelingEnabled)
            else null
            plan?.let { playbackDiagnostics.trace.hevc(it.report) }
            playbackDiagnostics.trace.detail(PlaybackTraceEvent.ERROR,
                "Media3 ${error.errorCode} • ${format?.sampleMimeType ?: "?"} ${codec ?: ""} " +
                    "${format?.width ?: 0}×${format?.height ?: 0} • suporte ${renderer?.rendererFormatSupport ?: -1}")
            // Keep the first unrendered resume target. The normal error callback below
            // owns the manual/auto setting, track transfer, route guards and incident limit.
            if (plan?.alternate != null && alternateHevc == null) {
                fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L).let { position ->
                    if (!loads.firstFrame && position == 0L) initialPositionMs ?: position else position
                }
                alternateHevc = plan.alternate
                latestOnError.value(null)
                return
            }
            if (
                (plan == null || plan.report.action == HevcAction.STANDARD) &&
                playerSettings.decoderPriority == DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON &&
                effectiveDecoderPriority != DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER &&
                error.isDecoderFailure()
            ) {
                Log.w(
                    TAG,
                    "Decoder failure (${error.errorCodeName}); retrying with app decoders",
                    error,
                )
                fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                decoderPriorityOverride = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                latestOnError.value(null)
                return
            }
            latestOnError.value(runBlocking { error.toDisplayMessage() })
        }

        fun showTransportFailure(message: StringResource) {
            playbackDiagnostics.trace.record(PlaybackTraceEvent.ERROR)
            latestOnError.value(runBlocking { getString(message) })
        }

        // Keep an unverified transfer pending only while the first natural TS load is
        // buffering. Never wait for a probe or jump after showing a frame to the user.
        scenes.expect(handoff?.scene as? HlsSceneWindow.Evidence)
        fun finishTransfer(basis: SceneBasis, target: Long? = null, duration: Long? = null) {
            if (liveChannel == null || handoff == null || liveChannel.pending !== handoff) return
            scenes.expect(null)
            (liveChannel.journal as? PlaybackLogRecorder)?.switched(handoff, basis, target, duration)
            liveChannel.finishSwitch(handoff, basis.verified)
            liveTrace.event(LiveTraceEvent.Handoff, detail = if (target != null) 1 else 0)
            if (target != null) {
                retryAfter.userDelayed = handoff.manual
                playlistRecovery.restore(target, handoff.manual)
            }
        }
        fun align(lastChance: Boolean) {
            if (liveChannel == null || handoff == null || liveChannel.pending !== handoff || !currentSession()) return
            val now = SystemClock.elapsedRealtime()
            val p = exoPlayer.livePlaylist()
            if (p == null || !handoff.fresh(now) || loads.firstFrame || playlistRecovery.manual ||
                exoPlayer.playerError != null || exoPlayer.currentTimeline.isEmpty) {
                finishTransfer(SceneBasis.DEFAULT)
                return
            }
            val defaultMs = exoPlayer.currentTimeline.getWindow(0, androidx.media3.common.Timeline.Window()).defaultPositionMs
            val result = decideScene(handoff, scenes, p, defaultMs, now, lastChance) ?: return
            val target = result.target?.takeIf { it in 0 until exoPlayer.duration }
            finishTransfer(if (target == null) SceneBasis.DEFAULT else result.basis, target, p.durationUs / 1000)
        }
        if (handoff?.scene != null) {
            val handler = android.os.Handler(exoPlayer.applicationLooper)
            scenes.onMatch = {
                handler.post {
                    if (liveChannel?.capture != null && scenes.onMatch != null &&
                        exoPlayer.playbackState == Player.STATE_BUFFERING) align(false)
                }
            }
        }

        val listener = object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (!currentSession() || timeline.isEmpty || reason != Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE) return
                val fraction = fractionResume.fraction
                if (fraction != null && !fractionResume.seekIssued) {
                    val durationMs = exoPlayer.duration
                    if (exoPlayer.isCurrentMediaItemLive || exoPlayer.isCurrentMediaItemDynamic) {
                        releaseFractionResumeHold()
                    } else if (durationMs > 0L && exoPlayer.isCurrentMediaItemSeekable) {
                        fractionResume.seekIssued = true
                        exoPlayer.seekTo((durationMs.toDouble() * fraction).toLong())
                    }
                }
                val playlist = exoPlayer.livePlaylist()
                playlistRecovery.timelineChanged(playlist)
                val defaultMs = timeline.getWindow(0, androidx.media3.common.Timeline.Window()).defaultPositionMs
                retryAfter.updateWindow(playlist, defaultMs)
                align(false)
            }

            override fun onPlayerError(error: PlaybackException) {
                if (currentSession()) finishTransfer(SceneBasis.DEFAULT)
                if (!currentSession() || waitingForRenewal.value || endedRepair.value) return
                val interval = error.findCause<MediaIntervalFailure>()
                if (interval != null) {
                    val position = exoPlayer.currentPosition
                    if (loads.firstFrame && !exoPlayer.isCurrentMediaItemLive && !exoPlayer.isCurrentMediaItemDynamic &&
                        exoPlayer.isCurrentMediaItemSeekable && position in 0 until exoPlayer.duration &&
                        retryAfter.remainingMs() == 0L && AppDns.internetValidated.value &&
                        exoPlayer.playWhenReady && openingAllowed.value() &&
                        lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                        progressive?.restartAfterChange(interval.reason) == true
                    ) {
                        fallbackStartPositionMs = position
                        reopenStalledSource("progressive representation changed")
                    } else showTransportFailure(Res.string.player_error_media_resource)
                    return
                }
                val http = error.findInvalidResponseCodeException()
                if (http != null && (http.responseCode == 404 || http.responseCode == 410)) {
                    // Analytics may be delivered just after onPlayerError. Let the player finish
                    // transitioning to IDLE before replacing its source. One job per attempt.
                    if (failureJob?.isActive == true) return
                    val attempt = playbackDiagnostics.attempt
                    failureJob = coroutineScope.launch {
                        delay(if (loads.match(http, SystemClock.elapsedRealtime()) == null) 150L else 1L)
                        if (currentSession() && attempt == playbackDiagnostics.attempt && exoPlayer.playerError === error &&
                            playlistRecovery.recover(http, loads.match(http, SystemClock.elapsedRealtime()), sourceUrl)
                        ) return@launch
                        if (currentSession() && attempt == playbackDiagnostics.attempt &&
                            exoPlayer.playerError != null && !waitingForRenewal.value && !endedRepair.value
                        ) {
                            if (retryAfter.remainingMs() > 0L) showTransportFailure(Res.string.player_error_retry_after)
                            else processError(error)
                        }
                    }
                } else {
                    failureJob?.cancel()
                    playlistRecovery.interrupt()
                    processError(error)
                }
            }

            private fun processError(error: PlaybackException) {
                syncPlayerViewKeepScreenOn()
                liveTrace.event(LiveTraceEvent.Error, code = error.errorCode)
                error.findCause<MediaTransportException>()?.let { failure ->
                    handlePlaybackHttpFailure(failure, ::retryAfterHttpConsent)
                    return
                }
                Log.e(
                    PLAYER_DIAGNOSTIC_TAG,
                    "error attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "code=${error.errorCodeName} cause=${error.cause?.javaClass?.simpleName ?: "none"} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)} " +
                        "bufferedMs=${exoPlayer.bufferedPosition.coerceAtLeast(0L)} " +
                        "durationMs=${exoPlayer.duration.coerceAtLeast(0L)} " +
                        "causeChain=${diagnosticThrowableChain(error)}",
                )

                if (error.findCause<CloudflareDns.LookupFailure>() != null || error.hasPlaybackTlsFailure()) {
                    reportPlayerError(error)
                    return
                }

                val httpError = error.findInvalidResponseCodeException()
                if (httpError != null && retryAfter.observe(httpError.responseCode, httpError.headerFields)) {
                    showTransportFailure(Res.string.player_error_retry_after)
                    return
                }
                if (error.errorCode in 6000..6999) {
                    showTransportFailure(Res.string.player_error_drm_terminal)
                    return
                }
                val failedResource = httpError?.let { loads.match(it, SystemClock.elapsedRealtime()) }
                if (failedResource == LiveResource.Manifest && (loads.established || manifest.active) &&
                    error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                ) {
                    if (retryAfter.remainingMs() > 0L) {
                        showTransportFailure(Res.string.player_error_retry_after)
                        return
                    }
                    repairManifest(httpError.responseCode)
                    return
                }
                val segmentMissing = failedResource == LiveResource.Segment && httpError?.responseCode == 404
                when (liveRecovery.onFailure(exoPlayer, error, segmentMissing)) {
                    Media3LiveRecovery.Result.Reopened -> {
                        playbackDiagnostics.trace.record(PlaybackTraceEvent.RECOVERY)
                        liveTrace.event(LiveTraceEvent.Recovery)
                        latestOnError.value(null)
                        return
                    }
                    Media3LiveRecovery.Result.Exhausted -> {
                        showTransportFailure(Res.string.player_error_live_window)
                        return
                    }
                    Media3LiveRecovery.Result.NotApplicable -> Unit
                }
                if (httpError != null && (httpError.responseCode == 404 || httpError.responseCode == 410) &&
                    (failedResource == LiveResource.Subtitle || failedResource == LiveResource.Key ||
                        failedResource == LiveResource.Audio || httpError.dataSpec.uri.toString() != sourceUrl)
                ) {
                    showTransportFailure(Res.string.player_error_media_resource)
                    return
                }

                val positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                val durationMs = exoPlayer.duration.coerceAtLeast(0L)
                val failure = error.toPlaybackSourceFailure()
                if (networkRepairJob?.isActive == true) return
                if (failure == PlaybackSourceFailure.ConnectionInterrupted && !isLocalFileSource &&
                    !isLanPlaybackSource(sourceUrl) && !AppDns.internetValidated.value
                ) {
                    val live = exoPlayer.isCurrentMediaItemLive
                    val failedAttempt = playbackDiagnostics.attempt
                    networkRepairJob = coroutineScope.launch {
                        val online = kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                            AppDns.internetValidated.first { it }
                            true
                        } == true
                        if (!httpScope.isCurrent || playbackDiagnostics.attempt != failedAttempt ||
                            exoPlayer.playerError !== error || retryAfter.remainingMs() > 0L
                        ) return@launch
                        if (live) {
                            if (online && liveRecovery.reconnect(exoPlayer)) {
                                recordExoEvent(PlaybackTraceEvent.RECOVERY)
                                liveTrace.event(LiveTraceEvent.Recovery)
                                latestOnError.value(null)
                            } else reportPlayerError(error)
                            return@launch
                        }
                        if (online && stallSession.onFailure(
                                failure,
                                exoPlayer.currentPosition.coerceAtLeast(0L),
                                exoPlayer.duration.coerceAtLeast(0L),
                            )
                        ) {
                            reopenStalledSource("network restored")
                        } else {
                            reportPlayerError(error)
                        }
                    }
                    return
                }
                if (!exoPlayer.isCurrentMediaItemLive &&
                    stallSession.onFailure(
                        failure = failure,
                        positionMs = positionMs,
                        durationMs = durationMs,
                    )
                ) {
                    val resumeMs = stallSession.prepareStartPositionMs()
                    Log.w(TAG, "Playback stalled at ${resumeMs}ms. Reopening at that position.")
                    Log.i(
                        PLAYER_DIAGNOSTIC_TAG,
                        "stall resume positionMs=$resumeMs durationMs=$durationMs",
                    )
                    reopenStalledSource("stall resume")
                    return
                }

                val isSourceError = error.errorCode in setOf(
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                ) ||
                        error.cause?.toString()?.contains("UnrecognizedInputFormatException") == true

                if (isSourceError && !exoPlayer.isCurrentMediaItemLive && !stallSession.probeAttempted) {
                    stallSession.markMimeProbe()
                    val failedAttempt = playbackDiagnostics.attempt
                    mimeProbeJob = coroutineScope.launch {
                        val probe = runCatching { probeMimeType(sourceUrl, sanitizedSourceHeaders, httpScope) }
                        if (!httpScope.isCurrent || playbackDiagnostics.attempt != failedAttempt ||
                            exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString() != sourceUrl
                        ) return@launch
                        when (val failure = probe.exceptionOrNull()) {
                            is kotlinx.coroutines.CancellationException -> throw failure
                            is MediaTransportException -> {
                                handlePlaybackHttpFailure(failure) {
                                    // Probe again so a generic MIME type can be resolved with the accepted policy.
                                    stallSession.retryMimeProbe()
                                    retryAfterHttpConsent()
                                }
                                return@launch
                            }
                            is javax.net.ssl.SSLException -> {
                                playbackDiagnostics.trace.record(PlaybackTraceEvent.ERROR)
                                latestOnError.value(getString(Res.string.player_error_tls_validation))
                                return@launch
                            }
                            null -> Unit
                            else -> throw failure
                        }
                        val probedMime = probe.getOrNull()
                        if (probedMime != null && probedMime != resolvedMediaItem.localConfiguration?.mimeType) {
                            fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                            // Never reuse spans from an older representation under this URL.
                            withContext(Dispatchers.IO) { VodCache.invalidate(sourceUrl) }
                            if (!httpScope.isCurrent || playbackDiagnostics.attempt != failedAttempt) return@launch
                            preserveAudioSelectionForReload("MIME retry")
                            playbackDiagnostics.trace.record(PlaybackTraceEvent.MIME_RETRY)
                            Log.d(TAG, "Playback failed with source error. Probed MIME type: $probedMime. Retrying...")
                            resolvedMediaItem = resolvedMediaItem.buildUpon()
                                .setMimeType(probedMime)
                                .build()
                            latestOnError.value(null)
                            return@launch
                        }
                        reportPlayerError(error)
                    }
                    return
                }

                reportPlayerError(error)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) align(true)
                val event = when (playbackState) {
                    Player.STATE_BUFFERING -> PlaybackTraceEvent.BUFFERING
                    Player.STATE_READY -> PlaybackTraceEvent.READY
                    Player.STATE_ENDED -> PlaybackTraceEvent.ENDED
                    else -> null
                }
                event?.let(::recordExoEvent)
                val stateName = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "UNKNOWN($playbackState)"
                }
                Log.d(TAG, "onPlaybackStateChanged: $stateName")
                if (playbackState == Player.STATE_READY) UsenetPlayback.markStartup(sourceUrl, "player_ready")
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "state=$stateName attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)} " +
                        "bufferedMs=${exoPlayer.bufferedPosition.coerceAtLeast(0L)} " +
                        "durationMs=${exoPlayer.duration.coerceAtLeast(0L)} " +
                        "playWhenReady=${exoPlayer.playWhenReady} " +
                        "terminalError=${exoPlayer.playerError?.errorCodeName ?: "none"}",
                )
                if (playbackState == Player.STATE_READY && fractionResume.isHolding) {
                    val awaitsVideoFrame = fractionResume.seekIssued &&
                        exoPlayer.currentTracks.containsType(C.TRACK_TYPE_VIDEO)
                    if (!awaitsVideoFrame) {
                        releaseFractionResumeHold()
                    } else {
                        // Some decoders need unpaused playback to deliver their first frame.
                        coroutineScope.launch {
                            delay(1_500L)
                            if (currentSession() && exoPlayer.playbackState == Player.STATE_READY) {
                                releaseFractionResumeHold()
                            }
                        }
                    }
                }
                if (playbackState == Player.STATE_READY) {
                    fallbackStartPositionMs = null
                    stallSession.onReady()
                    latestOnError.value(null)
                    exoPlayer.logCurrentTracks("STATE_READY")
                }
                syncPlayerViewKeepScreenOn()
                dispatchExoPlayerSnapshot()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) {
                    if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                        retryAfter.userDelayed = true
                        finishTransfer(SceneBasis.USER_COMMAND)
                    }
                    playlistRecovery.interrupt(manualDelay = retryAfter.userDelayed)
                    stallSession.resetStallTimer()
                }
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST && !playWhenReady) {
                    recordExoEvent(PlaybackTraceEvent.PAUSE)
                }
                if (playWhenReady) audioFocus.request()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) recordExoEvent(PlaybackTraceEvent.RESUME)
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "isPlaying=$isPlaying attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}",
                )
                syncPlayerViewKeepScreenOn()
                dispatchExoPlayerSnapshot()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    finishTransfer(SceneBasis.USER_COMMAND)
                    playlistRecovery.seek(newPosition.positionMs)
                    retryAfter.userDelayed = playlistRecovery.manual
                    liveRecovery.onSeek()
                    manifest.resetProgress()
                    vodContinuity.onSeek()
                    opening.interrupt()
                    stallSession.onSeek()
                    recordExoEvent(PlaybackTraceEvent.SEEK)
                }
            }

            override fun onRenderedFirstFrame() {
                if (fractionResume.seekIssued) releaseFractionResumeHold()
                finishTransfer(SceneBasis.DEFAULT)
                recordExoEvent(PlaybackTraceEvent.FIRST_FRAME)
                loads.rendered()
                liveTrace.event(LiveTraceEvent.FirstFrame)
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "firstFrame attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}",
                )
                // The frame is on screen: a Usenet release's startup ends here, before it reports playing.
                UsenetPlayback.onFirstFrame(sourceUrl)
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                dispatchExoPlayerSnapshot()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                dispatchExoPlayerSnapshot()
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoAspectRatio = videoSize.width.toFloat() / videoSize.height.toFloat()
                }
                playerViewRef?.post {
                    playerViewRef?.syncLibassOverlayGeometry()
                }
            }

            private var isBeingReplaced = false

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                // Only the new player may consume track requests saved for the rebuild.
                if (isBeingReplaced) return
                Log.d(TAG, "onTracksChanged: ${tracks.groups.size} groups total")
                if (!tracks.isEmpty) {
                    UsenetPlayback.markStartup(sourceUrl, "tracks_known")
                    val selected = tracks.groups.filter { it.isSelected }
                    liveTrace.event(
                        LiveTraceEvent.Tracks,
                        detail = selected.count { it.type == C.TRACK_TYPE_AUDIO },
                        code = selected.count { it.type == C.TRACK_TYPE_TEXT },
                    )
                }
                exoPlayer.logCurrentTracks("onTracksChanged")
                pendingAudioTrackSelection.firstOrNull()?.let { selection ->
                    if (tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                        pendingAudioTrackSelection.clear()
                        val restored = exoPlayer.restoreTrackSelection(selection)
                        Log.d(TAG, "onTracksChanged: restored pending audio selection=$restored")
                    }
                }
                pendingRecoverySubtitle.firstOrNull()?.let { selection ->
                    if (tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }) {
                        pendingRecoverySubtitle.clear()
                        exoPlayer.restoreTrackSelection(selection)
                    }
                }
                if (pendingSubtitleTrackIndex.isNotEmpty() && tracks.groups.isNotEmpty()) {
                    val idx = pendingSubtitleTrackIndex.removeAt(0)
                    Log.d(TAG, "onTracksChanged: applying pending subtitle selection index=$idx")
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, idx < 0)
                        .build()
                    if (idx >= 0) {
                        exoPlayer.selectTrackByIndex(C.TRACK_TYPE_TEXT, idx)
                    }
                }
                // Trigger player rebuild with video effects when ASS track becomes selected
                // and render mode is VIDEO_EFFECT.
                if (!videoEffectsNeeded && useLibass && libassRenderMode != "OVERLAY") {
                    val hasSelectedAss = tracks.groups.any { group ->
                        group.isSelected && group.type == C.TRACK_TYPE_TEXT &&
                            (0 until group.length).any { i ->
                                group.isTrackSelected(i) && group.getTrackFormat(i).isAssSubtitleFormat()
                            }
                    }
                    val hasDvVideo = tracks.groups.any { group ->
                        group.isSelected && group.type == C.TRACK_TYPE_VIDEO &&
                            (0 until group.length).any { i ->
                                group.getTrackFormat(i).sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
                            }
                    }
                    if (hasSelectedAss && !hasDvVideo) {
                        Log.d(TAG, "onTracksChanged: ASS track selected, triggering video effect rebuild")
                        // Save current subtitle selection to restore after rebuild.
                        // Find the selected text track index in the current tracks.
                        var selectedSubIdx = -1
                        var textIdx = 0
                        for (group in tracks.groups) {
                            if (group.type != C.TRACK_TYPE_TEXT) continue
                            for (i in 0 until group.length) {
                                if (group.isTrackSelected(i)) {
                                    selectedSubIdx = textIdx
                                }
                                textIdx++
                            }
                        }
                        if (selectedSubIdx >= 0) {
                            pendingSubtitleTrackIndex.clear()
                            pendingSubtitleTrackIndex.add(selectedSubIdx)
                        }
                        preserveAudioSelectionForReload("ASS video effect")
                        fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                        isBeingReplaced = true
                        videoEffectsNeeded = true
                    }
                }
                dispatchExoPlayerSnapshot()
            }

        }
        exoPlayer.addListener(listener)
        val usenetStartupListener = object : AnalyticsListener {
            override fun onLoadStarted(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                retryCount: Int,
            ) = loads.started(loadEventInfo.loadTaskId)

            override fun onLoadCompleted(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
            ) {
                loads.completed(loadEventInfo.loadTaskId)
                if (mediaLoadData.dataType == C.DATA_TYPE_MANIFEST) {
                    playlistRecovery.playlistLoaded(loadEventInfo.dataSpec.uri.toString(), loadEventInfo.uri.toString())
                }
            }

            override fun onLoadCanceled(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
            ) {
                loads.canceled(loadEventInfo.loadTaskId)
                liveTrace.event(LiveTraceEvent.LoadCanceled, detail = mediaLoadData.dataType)
            }

            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean,
            ) {
                if (!currentSession()) return
                val transportError = error.findCause<MediaTransportException>()
                if (transportError?.requiresConsent == true) {
                    handlePlaybackHttpFailure(transportError, ::retryAfterHttpConsent)
                }
                val httpError = error.findCause<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                val resource = loads.failed(loadEventInfo, mediaLoadData, error)
                retryAfter.takeSegmentWait(loadEventInfo.loadTaskId)?.let { wait ->
                    liveTrace.event(LiveTraceEvent.SegmentWait, detail = wait.toInt(), resource = resource)
                }
                if (wasCanceled) {
                    loads.canceled(loadEventInfo.loadTaskId)
                    // Media3 flags final loader errors separately from a user's onLoadCanceled.
                    if (httpError != null && loads.established && resource == LiveResource.Manifest) {
                        playlistRecovery.schedule(coroutineScope, httpError, loadEventInfo.uri.toString(),
                            eventTime.totalBufferedDurationMs)
                    }
                }
                liveTrace.event(
                    LiveTraceEvent.LoadError, detail = mediaLoadData.dataType, code = httpError?.responseCode,
                    resource = resource, beforeFrame = !loads.firstFrame,
                    aheadMs = exoPlayer.totalBufferedDuration.coerceAtLeast(0L),
                )
            }

            override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                recordExoEvent(PlaybackTraceEvent.AUDIO_ADVANCES)
                liveTrace.event(LiveTraceEvent.AudioAdvance)
            }

            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) {
                liveTrace.event(LiveTraceEvent.AudioUnderrun, detail = elapsedSinceLastFeedMs.coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
            }

            private fun observeHevc(format: Format?) {
                val report = hevc.playing(format) ?: return
                playbackDiagnostics.trace.hevc(report)
                // Prepare packaged assets only. Hardware keeps the first attempt and
                // no network or second decoder is started by this optimization.
                if (report.profile == 2 && report.compatible == 0 && !MpvAssets.ready) {
                    coroutineScope.launch(Dispatchers.IO) { runCatching { MpvAssets.ensure(context) } }
                }
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                if (currentSession()) observeHevc(format)
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                if (!currentSession()) return
                val format = exoPlayer.videoFormat
                hevc.initialized = decoderName
                observeHevc(format)
                val name = decoderName.takeIf { it.matches(Regex("[A-Za-z0-9_.-]{1,96}")) } ?: "vídeo"
                playbackDiagnostics.trace.detail(PlaybackTraceEvent.DECODER,
                    "$name • ${format?.sampleMimeType} • ${format?.width}×${format?.height}")
                UsenetPlayback.markStartup(sourceUrl, "decoder_ready")
                UsenetPlayback.markStartupValue(sourceUrl, "decoder_init_duration", initializationDurationMs)
            }
        }
        exoPlayer.addAnalyticsListener(usenetStartupListener)
        onDispose {
            PlayerPictureInPictureManager.registerPausePlaybackCallback(null)
            PlayerPictureInPictureManager.registerTogglePlaybackCallback(null)
            scenes.expect(null)
            playlistRecovery.discard()
            failureJob?.cancel()
            mimeProbeJob?.cancel()
            networkRepairJob?.cancel()
            exoPlayer.removeListener(listener)
            exoPlayer.removeAnalyticsListener(usenetStartupListener)
            playerViewRef?.keepScreenOn = false
            subtitleSelectionJob?.cancel()
            sidecarController.stopSidecarAddonSubtitle(clearView = true)
        }
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> exoPlayer.playWhenReady =
                    latestPlayWhenReady.value && !fractionResume.isHolding
                Lifecycle.Event.ON_STOP -> {
                    val isInPictureInPicture =
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity?.isInPictureInPictureMode == true
                    val isFinishing = activity?.isFinishing == true
                    val hasActiveNowPlayingSession = nowPlayingController.isActive
                    if ((!isInPictureInPicture && !hasActiveNowPlayingSession) || isFinishing) {
                        exoPlayer.pause()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            playerViewRef?.releaseLibassOverlay()
            exoPlayer.releaseWithAssSupportCompat()
            if (VodCache.playheadBytesProvider != null) {
                VodCache.playheadBytesProvider = null
            }
            VodCache.evictCachedSession()
        }
    }

    DisposableEffect(exoPlayer, playerSettings.vodCacheEnabled) {
        if (!playerSettings.vodCacheEnabled) {
            return@DisposableEffect onDispose { }
        }
        val provider = {
            val duration = exoPlayer.duration
            val position = exoPlayer.currentPosition
            val bitrate = exoPlayer.videoFormat?.bitrate ?: 0
            if (duration > 0L && position > 0L && bitrate > 0) {
                position * bitrate.toLong() / 8_000L
            } else {
                0L
            }
        }
        VodCache.playheadBytesProvider = provider
        onDispose {
            if (VodCache.playheadBytesProvider === provider) {
                VodCache.playheadBytesProvider = null
            }
        }
    }

    LaunchedEffect(exoPlayer, playWhenReady) {
        exoPlayer.playWhenReady = !fractionResume.isHolding &&
            (dashPlayIntent?.let { it && latestPlayWhenReady.value } ?: latestPlayWhenReady.value)
        dashPlayIntent = null
        syncPlayerViewKeepScreenOn()
        dispatchExoPlayerSnapshot()
    }

    val latestChapterSourceUrl = rememberUpdatedState(sourceUrl)
    val latestChapterSourceHeaders = rememberUpdatedState(sanitizedSourceHeaders)
    LaunchedEffect(exoPlayer) {
        onControllerReady(
            autoSyncCoordinator.wrap(object : PlayerEngineController { // AutoSync hook
                override fun recordEngineEvent(reason: String) = playbackDiagnostics.trace.detail(PlaybackTraceEvent.RECOVERY, reason)
                override val playbackEngine = AndroidPlaybackEngine.ExoPlayer
                override fun canReadContent(url: String) = context.hasPlaybackGrant(url)
                override val failedOnMediaFormat: Boolean
                    get() = exoPlayer.playerError?.let { error ->
                        error.isDecoderFailure() || error.errorCode in setOf(
                            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                        )
                    } == true

                private val audioTrackCache = AudioTrackCache()

                override fun play() {
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                }

                // Media3's Matroska extractor skips chapters, so they are read from the file, as in
                // NuvioTV: when the chapter UI or skip intro needs them, and only for Matroska/WebM,
                // which spares MP4 and HLS the extra request.
                override suspend fun getChapters(): List<PlayerChapter> {
                    val settings = PlayerSettingsRepository.uiState.value
                    val read = shouldReadExoChapters(
                        chaptersEnabled = settings.androidExoChaptersEnabled,
                        skipIntroEnabled = settings.skipIntroEnabled,
                        containerMimeType = exoPlayer.videoFormat?.containerMimeType,
                    )
                    if (!read) return emptyList()
                    return MatroskaChapterLoader.load(latestChapterSourceUrl.value, latestChapterSourceHeaders.value)
                }

                override fun pause() {
                    exoPlayer.pause()
                }

                override fun seekTo(positionMs: Long) {
                    exoPlayer.seekTo(positionMs.coerceAtLeast(0L))
                }

                override fun seekBy(offsetMs: Long) {
                    exoPlayer.seekTo((exoPlayer.currentPosition + offsetMs).coerceAtLeast(0L))
                }

                override fun retry() {
                    if (retryAfter.remainingMs() > 0L) {
                        coroutineScope.launch { latestOnError.value(getString(Res.string.player_error_retry_after)) }
                        return
                    }
                    exoPlayer.prepare()
                }

                override fun setPlaybackSpeed(speed: Float) {
                    exoPlayer.setPlaybackSpeed(speed)
                }

                override fun updateNowPlayingMetadata(info: PlayerNowPlayingInfo) {
                    nowPlayingController.updateMetadata(info)
                }

                override fun clearNowPlayingInfo() {
                    nowPlayingController.clear()
                }

                override fun getAudioTracks(): List<AudioTrack> =
                    audioTrackCache.tracks(exoPlayer, context)

                override suspend fun getMediaInfo(): PlayerMediaInfo {
                    val video = exoPlayer.videoFormat
                    val audio = exoPlayer.audioFormat
                    return PlayerMediaInfo(
                        videoCodec = exoVideoCodec(video),
                        videoWidth = video?.width?.takeIf { it > 0 },
                        videoHeight = video?.height?.takeIf { it > 0 },
                        videoFrameRate = video?.frameRate?.takeIf { it > 0f },
                        videoBitrate = video?.bitrate?.takeIf { it > 0 },
                        audioCodec = CustomDefaultTrackNameProvider.formatNameFromMime(audio?.sampleMimeType),
                        audioChannels = audio?.channelCount?.takeIf { it > 0 },
                        audioSampleRate = audio?.sampleRate?.takeIf { it > 0 },
                        audioProfiles = exoAudioProfiles(audio),
                        hdr = video?.hdrFormats().orEmpty(),
                        bitDepth = video?.exoBitDepth(),
                    )
                }

                override fun getSubtitleTracks(): List<SubtitleTrack> {
                    val tracks = exoPlayer.extractSubtitleTracks(context)
                    Log.d(TAG, "getSubtitleTracks: found ${tracks.size} tracks")
                    tracks.forEach { t ->
                        Log.d(TAG, "  track idx=${t.index} id=${t.id} label='${t.label}' lang=${t.language} selected=${t.isSelected}")
                    }
                    return tracks
                }

                override fun selectAudioTrack(index: Int) {
                    exoPlayer.selectTrackByIndex(C.TRACK_TYPE_AUDIO, index)
                }

                override fun applyAudioLanguagePreferences(languages: List<String>) {
                    // Only called without a chosen track, so an automatic one must not outlive its languages.
                    pendingAudioTrackSelection.clear()
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setPreferredAudioLanguages(*languages.toTypedArray())
                        .build()
                }

                override fun selectSubtitleTrack(index: Int) {
                    Log.d(TAG, "selectSubtitleTrack: index=$index")
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    if (index < 0) {
                        Log.d(TAG, "selectSubtitleTrack: disabling text tracks")
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .build()
                        return
                    }
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .build()
                    exoPlayer.selectTrackByIndex(C.TRACK_TYPE_TEXT, index)
                    Log.d(TAG, "selectSubtitleTrack: after selection, textDisabled=${exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
                    exoPlayer.logCurrentTracks("after selectSubtitleTrack")
                }

                override fun setSubtitleUri(url: String) {
                    Log.d(TAG, "setSubtitleUri: url=${url.redactedForLogs()}")
                    subtitleSelectionJob?.cancel()
                    if (sidecarController.canAttachAddonSubtitleViaSidecar(url, useLibass)) {
                        Log.d(TAG, "setSubtitleUri: using buffer-preserving sidecar for url=${url.redactedForLogs()}")
                        val headers = externalSubtitles.firstOrNull { it.url == url }?.headers.orEmpty()
                        val attached = loadAddonSidecar(url, headers)
                        if (attached) {
                            attachedAddonSubtitleConfig = null
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build()
                            return
                        }
                    }
                    subtitleSelectionJob = coroutineScope.launch {
                        val currentPosition = exoPlayer.currentPosition
                        val wasPlaying = exoPlayer.isPlaying
                        val currentMediaItem = exoPlayer.currentMediaItem ?: run {
                            Log.e(TAG, "setSubtitleUri: currentMediaItem is null, aborting")
                            return@launch
                        }
                        preserveAudioSelectionForReload("setSubtitleUri")
                        val resolvedMime = PlayerSubtitleUtils.mimeTypeFromUrl(url)
                        selectedExternalSubtitleMimeType = resolvedMime
                        Log.d(TAG, "setSubtitleUri: currentPosition=$currentPosition, wasPlaying=$wasPlaying")
                        val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(markedSubtitleUri(url))
                            .setId(addonSubtitleTrackId(url))
                            .setMimeType(resolvedMime)
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .setRoleFlags(C.ROLE_FLAG_SUBTITLE)
                            .build()
                        Log.d(
                            TAG,
                            "setSubtitleUri: subtitleConfig built, uri=${url.redactedForLogs()}, mime=${subtitleConfig.mimeType}, selectionFlags=${subtitleConfig.selectionFlags}"
                        )
                        attachedAddonSubtitleConfig = subtitleConfig
                        val newMediaItem = currentMediaItem.buildUpon()
                            .setSubtitleConfigurations(listOf(subtitleConfig))
                            .build()
                        Log.d(TAG, "setSubtitleUri: newMediaItem subtitleConfigs count=${newMediaItem.localConfiguration?.subtitleConfigurations?.size}")
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setPreferredTextRoleFlags(C.ROLE_FLAG_SUBTITLE)
                            .build()
                        Log.d(TAG, "setSubtitleUri: track params set before prepare, textDisabled=${exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
                        exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = wasPlaying
                        Log.d(TAG, "setSubtitleUri: prepare() called, waiting for STATE_READY")
                    }
                }

                override fun clearExternalSubtitle() {
                    Log.d(TAG, "clearExternalSubtitle called")
                    subtitleSelectionJob?.cancel()
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    selectedExternalSubtitleMimeType = null
                    attachedAddonSubtitleConfig = null
                    val currentPosition = exoPlayer.currentPosition
                    val wasPlaying = exoPlayer.isPlaying
                    val currentMediaItem = exoPlayer.currentMediaItem ?: return
                    if (currentMediaItem.localConfiguration?.subtitleConfigurations?.isNotEmpty() == true) {
                        preserveAudioSelectionForReload("clearExternalSubtitle")
                        val newMediaItem = currentMediaItem.buildUpon()
                            .setSubtitleConfigurations(emptyList())
                            .build()
                        exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = wasPlaying
                    } else {
                        selectSubtitleTrack(-1)
                    }
                    Log.d(TAG, "clearExternalSubtitle: done, position=$currentPosition")
                }

                override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
                    Log.d(TAG, "clearExternalSubtitleAndSelect: trackIndex=$trackIndex")
                    subtitleSelectionJob?.cancel()
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    selectedExternalSubtitleMimeType = null
                    attachedAddonSubtitleConfig = null
                    val currentPosition = exoPlayer.currentPosition
                    val wasPlaying = exoPlayer.isPlaying
                    val currentMediaItem = exoPlayer.currentMediaItem ?: return
                    if (currentMediaItem.localConfiguration?.subtitleConfigurations?.isNotEmpty() == true) {
                        pendingSubtitleTrackIndex.clear()
                        pendingSubtitleTrackIndex.add(trackIndex)
                        preserveAudioSelectionForReload("clearExternalSubtitleAndSelect")
                        val newMediaItem = currentMediaItem.buildUpon()
                            .setSubtitleConfigurations(emptyList())
                            .build()
                        exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = wasPlaying
                    } else {
                        pendingSubtitleTrackIndex.clear()
                        selectSubtitleTrack(trackIndex)
                    }
                    Log.d(TAG, "clearExternalSubtitleAndSelect: done, pending=$trackIndex position=$currentPosition")
                }

                override fun applySubtitleStyle(style: SubtitleStyleState) {
                    currentSubtitleStyle = style
                    exoPlayer.getAssHandlerCompat()?.applyAssFontScaleCompat(style.assScale.toFloat())
                    playerViewRef?.subtitleView?.setCues(subtitlePresenter.refresh())
                    playerViewRef?.applySubtitleStyle(style, pipVideoHeightPx)
                }

                override fun applySubtitlePreferences(
                    preferredLanguage: String,
                    secondaryPreferredLanguage: String?,
                    useForcedSubtitles: Boolean,
                    autoSelectionApplied: Boolean,
                    hasActiveSubtitle: Boolean,
                    useCustomSubtitles: Boolean,
                ) {
                    exoPlayer.applySubtitleTrackPreferences(
                        preferredLanguage = preferredLanguage,
                        useForcedSubtitles = useForcedSubtitles,
                        autoSelectionApplied = autoSelectionApplied,
                        hasActiveSubtitle = hasActiveSubtitle,
                        useCustomSubtitles = useCustomSubtitles,
                    )
                }

                override fun setSubtitleDelayMs(delayMs: Int) {
                    subtitleDelayMs = delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
                    exoPlayer.getAssHandlerCompat()?.let {
                        it.subtitleDelayUs = subtitleDelayMs.toLong() * 1000L
                    }
                }

                override val rendersAssNatively: Boolean
                    get() = exoPlayer.getAssHandlerCompat() != null

                override val supportsAudioDelay = true

                override fun setAudioDelayMs(delayMs: Int) {
                    val delayUs = delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS).toLong() * 1000L
                    audioDelayUs.set(delayUs)
                    exoPlayer.getAssHandlerCompat()?.audioDelayUs = delayUs
                }

                override val supportsAudioAmplification = true

                override fun setAudioAmplificationDb(db: Int) {
                    audioAmplificationDb.set(db.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB))
                }

                override fun isCenterMixActive(): Boolean =
                    ffmpegAudioRenderer.get()?.isCenterMixActive() == true

                override fun setCenterMixLevelDb(db: Int) {
                    val clamped = db.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
                    centerMixLevelDb.set(clamped)
                    ffmpegAudioRenderer.get()?.setCenterMixLevelDb(clamped)
                }

                override val supportsNightMode = true

                override fun setNightMode(mode: NightMode) {
                    nightMode.set(mode)
                }
            }),
        )
    }

    LaunchedEffect(exoPlayer) {
        val monitorRemoteVod = !isLocalFileSource && !isLoopbackPlaybackSource(sourceUrl)
        val needsInternet = !isLocalFileSource && !isLanPlaybackSource(sourceUrl)
        var networkGeneration = Long.MIN_VALUE
        var networkAvailable = false
        while (isActive) {
            dispatchExoPlayerSnapshot()
            val currentNetwork = AppDns.networkChanges.value
            val available = !needsInternet || AppDns.internetValidated.value
            if (currentNetwork != networkGeneration || available != networkAvailable) {
                if (networkGeneration != Long.MIN_VALUE) playlistRecovery.interrupt()
                networkGeneration = currentNetwork
                networkAvailable = available
                stallSession.resetStallTimer()
                opening.interrupt()
                liveRecovery.resetWatchdog()
            }
            if (manifest.active && manifest.remainingMs == 0L && currentSession() &&
                !waitingForRenewal.value && !endedRepair.value && exoPlayer.playerError == null
            ) {
                liveTrace.event(LiveTraceEvent.ManifestTimeout)
                manifestFailure(false)
                exoPlayer.stop()
            }
            val recoveryAllowed = !manifest.active && !endedRepair.value && httpScope.isCurrent && pendingHttpConsent == null &&
                exoPlayer.playWhenReady && !exoPlayer.isPlayingAd && exoPlayer.playerError == null &&
                exoPlayer.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                (exoPlayer.playbackState == Player.STATE_READY || exoPlayer.playbackState == Player.STATE_BUFFERING) &&
                retryAfter.remainingMs() == 0L
            val monitorOpening = supervisedVod() && opening.action != OpeningMonitor.Action.Confirmed
            if (monitorOpening && recoveryAllowed && networkAvailable && currentSession() && openingAllowed.value() &&
                latestPlayWhenReady.value && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                val action = opening.sample(
                    SystemClock.elapsedRealtime(), exoPlayer.playbackState == Player.STATE_READY,
                    loads.firstFrame, exoPlayer.currentPosition, exoPlayer.bufferedPosition,
                    exoPlayer.audioDecoderCounters?.renderedOutputBufferCount ?: 0,
                    exoPlayer.videoDecoderCounters?.renderedOutputBufferCount ?: 0,
                )
                if (action == OpeningMonitor.Action.Reopen) {
                    fallbackStartPositionMs = exoPlayer.currentPosition.takeIf { it > 0 } ?: initialPositionMs
                    reopenStalledSource("remote video opening")
                    delay(500L)
                    continue
                }
            } else {
                opening.interrupt()
            }
            val stalledMpd = if (recoveryAllowed && effectiveMimeType == MimeTypes.APPLICATION_MPD &&
                exoPlayer.playbackState == Player.STATE_BUFFERING && sourceAudioUrl.isNullOrBlank()
            ) loads.stalledMpd(SystemClock.elapsedRealtime(), exoPlayer.totalBufferedDuration) else null
            if (stalledMpd != null) {
                repairManifest(stalledMpd)
            } else if (exoPlayer.isCurrentMediaItemLive && liveRecovery.monitor(
                    exoPlayer, SystemClock.elapsedRealtime(), recoveryAllowed && (networkAvailable || !monitorRemoteVod),
                )
            ) {
                recordExoEvent(PlaybackTraceEvent.RECOVERY)
                liveTrace.event(LiveTraceEvent.Recovery)
            }
            if (!monitorOpening && monitorRemoteVod && !exoPlayer.isCurrentMediaItemLive && !exoPlayer.isCurrentMediaItemDynamic &&
                stallSession.onProgressSample(
                    nowMs = SystemClock.elapsedRealtime(),
                    positionMs = exoPlayer.currentPosition,
                    bufferedPositionMs = exoPlayer.bufferedPosition,
                    durationMs = exoPlayer.duration,
                    rendering = exoPlayer.isPlaying,
                    mayRecover = recoveryAllowed && exoPlayer.isCurrentMediaItemSeekable && networkAvailable,
                )
            ) {
                reopenStalledSource("no playback or buffer progress")
            }
            delay(250L)
        }
    }

    pendingHttpConsent?.let { (reason, resume) ->
        fun cancel() {
            pendingHttpConsent = null
            httpScope.decline()
            latestOnError.value(runBlocking { getString(reason.label()) })
        }
        AlertDialog(
            onDismissRequest = ::cancel,
            title = { Text(stringResource(Res.string.playback_http_title)) },
            text = { Text(stringResource(Res.string.playback_http_prompt)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingHttpConsent = null
                    if (httpScope.grantOnce()) {
                        latestOnError.value(null)
                        resume()
                    }
                }) { Text(stringResource(Res.string.playback_http_once)) }
            },
            dismissButton = {
                TextButton(onClick = ::cancel) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
    }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    useController = useNativeController
                    layoutParams = android.view.ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    player = exoPlayer
                    keepScreenOn = exoPlayer.shouldKeepPlayerScreenOn()
                    this.resizeMode = resizeMode.toExoResizeMode()
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    playerViewRef = this
                    sidecarController.bindSubtitleView(this.subtitleView)
                    subtitleView?.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            context.findActivity()?.isInPictureInPictureMode == true
                        val size = IntSize(
                            view.width - view.paddingLeft - view.paddingRight,
                            view.height - view.paddingTop - view.paddingBottom,
                        )
                        if (!inPip && size.width > 0 && size.height > 0) playerSizeOutsidePip = size
                    }
                    syncLibassOverlay(
                        player = exoPlayer,
                        enabled = useLibass,
                        renderMode = libassRenderMode,
                        tunnelingEnabled = playerSettings.tunnelingEnabled,
                    )
                    if (subtitleStyleGuard.shouldApply(this, currentSubtitleStyle, pipVideoHeightPx)) {
                        applySubtitleStyle(currentSubtitleStyle, pipVideoHeightPx)
                    }
                }
            },
            update = { playerView ->
                playerView.player = exoPlayer
                playerView.useController = useNativeController
                playerView.resizeMode = resizeMode.toExoResizeMode()
                playerViewRef = playerView
                sidecarController.bindSubtitleView(playerView.subtitleView)
                syncPlayerViewKeepScreenOn()
                playerView.syncLibassOverlay(
                    player = exoPlayer,
                    enabled = useLibass,
                    renderMode = libassRenderMode,
                    tunnelingEnabled = playerSettings.tunnelingEnabled,
                )
                if (subtitleStyleGuard.shouldApply(playerView, currentSubtitleStyle, pipVideoHeightPx)) {
                    playerView.applySubtitleStyle(currentSubtitleStyle, pipVideoHeightPx)
                }
            },
        )
        StyledSubtitleOverlay(subtitlePresenter.cues, currentSubtitleStyle)
    }
}

@Composable
private fun LibmpvPlayerSurface(
    session: NativeMediaSession,
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    modifier: Modifier,
    playWhenReady: Boolean,
    resizeMode: PlayerResizeMode,
    videoOutput: AndroidLibmpvVideoOutput,
    hardwareDecodingEnabled: Boolean,
    yuv420pEnabled: Boolean,
    preferredSubtitleLanguage: String?,
    startPositionMs: Long,
    startFraction: Float?,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSnapshot = rememberUpdatedState(onSnapshot)
    val latestOnError = rememberUpdatedState(onError)
    val latestPlayWhenReady = rememberUpdatedState(playWhenReady)
    val coroutineScope = rememberCoroutineScope()
    val playbackDiagnostics = remember(session) { PlaybackDiagnostics(session.trace) }
    DisposableEffect(playbackDiagnostics) {
        onDispose { playbackDiagnostics.trace.finish() }
    }
    LaunchedEffect(playbackDiagnostics) {
        var last = AppDns.networkChanges.value
        AppDns.networkChanges.collect { generation ->
            if (generation != last) playbackDiagnostics.trace.record(PlaybackTraceEvent.NETWORK)
            last = generation
        }
    }
    val sanitizedSourceHeaders = remember(sourceHeaders) {
        sanitizePlaybackHeaders(sourceHeaders)
    }
    val measureTerminal = LocalPlaybackProbe.current != null
    var playerViewRef by remember { mutableStateOf<NuvioLibmpvView?>(null) }
    val autoSyncCoordinator = rememberLibmpvAutoSyncCoordinator( // AutoSync hook
        scope = coroutineScope,
        sourceUrl = sourceUrl,
        sourceHeaders = sanitizedSourceHeaders,
        externalSubtitles = externalSubtitles,
        preferredSubtitleLanguage = preferredSubtitleLanguage,
        getMpvHost = { playerViewRef },
        onSubtitleDelayChanged = { delayMs -> playerViewRef?.setSubtitleDelayMs(delayMs) },
    )
    val nowPlayingController = remember(context, playerViewRef) {
        playerViewRef?.let { view ->
            AndroidPlayerNowPlayingController(
                context = context,
                controls = AndroidPlayerNowPlayingController.PlaybackControls(
                    play = { view.setPaused(false) },
                    pause = { view.setPaused(true) },
                    seekTo = { positionMs -> view.seekToMs(positionMs) },
                    seekBy = { offsetMs -> view.seekByMs(offsetMs) },
                ),
            )
        }
    }

    DisposableEffect(nowPlayingController) {
        onDispose { nowPlayingController?.release() }
    }

    val mpvPaused = remember { AtomicBoolean(true) }
    val watchdogFailure = remember(playerViewRef) { AtomicBoolean(false) }
    val audioFocus = remember(context) {
        PlayerAudioFocus(
            context = context,
            playWhenReady = { !mpvPaused.get() },
            pause = { playerViewRef?.setPaused(true) },
            resume = { playerViewRef?.setPaused(false) },
        )
    }

    DisposableEffect(audioFocus) {
        onDispose { audioFocus.abandon() }
    }

    DisposableEffect(lifecycleOwner, nowPlayingController) {
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            val view = playerViewRef ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_START -> view.setPaused(!latestPlayWhenReady.value)
                Lifecycle.Event.ON_STOP -> {
                    val isInPictureInPicture =
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity?.isInPictureInPictureMode == true
                    val isFinishing = activity?.isFinishing == true
                    val hasActiveNowPlayingSession = nowPlayingController?.isActive == true
                    if ((!isInPictureInPicture && !hasActiveNowPlayingSession) || isFinishing) {
                        view.setPaused(true)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(playerViewRef, nowPlayingController) {
        val view = playerViewRef ?: return@DisposableEffect onDispose {}
        val errorLog = MpvErrorLog()
        val observing = AtomicBoolean(true)
        // A burst of cache, track and seek notifications needs only the newest
        // state. Keep a trailing read when an event arrives during a native poll.
        val requests = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        val snapshots = coroutineScope.launch(Dispatchers.Main.immediate) {
            for (request in requests) {
                val snapshot = view.snapshot()
                if (!observing.get() || view !== playerViewRef) break
                latestOnSnapshot.value(snapshot)
                nowPlayingController?.syncPlayback(snapshot)
                view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
            }
        }
        fun dispatchSnapshot() { requests.trySend(Unit) }
        val observer = object : MPV.EventObserver {
            override fun eventProperty(property: String) {
                if (!observing.get()) return
                if (property == "sub-text" || property == "sid" || property == "current-tracks/sub/codec") view.updateStyledSubtitle()
            }
            override fun eventProperty(property: String, value: Long) {
                if (!observing.get()) return
                if (property == "sid") view.updateStyledSubtitle()
                if (property == "cache-buffering-state") {
                    dispatchSnapshot()
                }
            }
            override fun eventProperty(property: String, value: Boolean) {
                if (!observing.get()) return
                if (property == "idle-active") view.startupIdle = value
                if (property == "eof-reached" && value) {
                    Log.w(
                        PLAYER_DIAGNOSTIC_TAG,
                        "mpv_property=eof-reached value=true attempt=${playbackDiagnostics.attempt} " +
                            "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                    )
                }
                if (property == "pause") {
                    mpvPaused.set(value)
                    if (!value) coroutineScope.launch(Dispatchers.Main.immediate) { audioFocus.request() }
                }
                when (property) {
                    "seeking" -> if (value) playbackDiagnostics.trace.record(PlaybackTraceEvent.SEEK)
                    "paused-for-cache" -> if (view.hasLoadedFile()) {
                        playbackDiagnostics.trace.record(if (value) PlaybackTraceEvent.BUFFERING else PlaybackTraceEvent.RESUME)
                    }
                    "pause" -> if (value && view.hasLoadedFile()) playbackDiagnostics.trace.record(PlaybackTraceEvent.PAUSE)
                }
                if (property == "eof-reached" || property == "pause" || property == "paused-for-cache" || property == "seeking") {
                    dispatchSnapshot()
                }
            }
            override fun eventProperty(property: String, value: String) {
                if (!observing.get()) return
                if (property == "sub-text" || property == "sid" || property == "current-tracks/sub/codec") view.updateStyledSubtitle()
            }
            override fun eventProperty(property: String, value: Double) {
                if (!observing.get()) return
                if (property == "demuxer-cache-duration" && !view.hasLoadedFile() && value.isFinite()) {
                    view.startupCacheSeconds = value
                }
                if (property == "duration" || property == "speed") {
                    dispatchSnapshot()
                }
            }
            override fun eventProperty(property: String, value: MPVNode) {
                if (!observing.get()) return
                if (property == "track-list") {
                    view.refreshTracks(context)
                    view.updateStyledSubtitle()
                    dispatchSnapshot()
                }
            }
            override fun event(eventId: Int, data: MPVNode) {
                if (!observing.get()) return
                when (eventId) {
                    MPV.mpvEvent.MPV_EVENT_START_FILE -> {
                        view.onFileStarted()
                        watchdogFailure.set(false)
                        errorLog.clear()
                        Log.i(
                            PLAYER_DIAGNOSTIC_TAG,
                            "mpv_event=START_FILE attempt=${playbackDiagnostics.attempt} " +
                                "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                        )
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            if (!observing.get()) return@launch
                            latestOnError.value(null)
                            val snapshot = PlayerPlaybackSnapshot()
                            latestOnSnapshot.value(snapshot)
                            nowPlayingController?.syncPlayback(snapshot)
                        }
                    }
                    MPV.mpvEvent.MPV_EVENT_FILE_LOADED,
                    MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                        val milestone = if (eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED) {
                            PlaybackTraceEvent.READY
                        } else {
                            PlaybackTraceEvent.RESUME
                        }
                        playbackDiagnostics.trace.record(milestone)
                        if (eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED) {
                            view.onFileLoaded()
                            // An audio-only source may never render a video frame.
                            val attempt = view.startupAttemptId()
                            coroutineScope.launch {
                                delay(1500L)
                                view.attachStartupSubtitles(attempt)
                            }
                        } else {
                            view.attachStartupSubtitles(view.startupAttemptId())
                        }
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            if (!observing.get()) return@launch
                            latestOnError.value(null)
                            val snapshot = view.snapshot()
                            Log.i(
                                PLAYER_DIAGNOSTIC_TAG,
                                "mpv_event=${if (eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED) "FILE_LOADED" else "PLAYBACK_RESTART"} " +
                                    "attempt=${playbackDiagnostics.attempt} " +
                                    "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                                    "positionMs=${snapshot.positionMs} bufferedMs=${snapshot.bufferedPositionMs} " +
                                    "durationMs=${snapshot.durationMs}",
                            )
                            latestOnSnapshot.value(snapshot)
                            nowPlayingController?.syncPlayback(snapshot)
                        }
                    }
                    MPV.mpvEvent.MPV_EVENT_END_FILE -> {
                        val endReason = data.nodeString("reason")
                        val fileError = data.nodeString("file_error")
                        val endCode = data.nodeInt("error")
                        val endFileJson = data.toJson()
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            if (!observing.get()) return@launch
                            val snapshot = view.snapshot()
                            Log.w(
                                PLAYER_DIAGNOSTIC_TAG,
                                "mpv_event=END_FILE attempt=${playbackDiagnostics.attempt} " +
                                    "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                                    "positionMs=${snapshot.positionMs} bufferedMs=${snapshot.bufferedPositionMs} " +
                                    "durationMs=${snapshot.durationMs} eof=${snapshot.isEnded} " +
                                    "data=${diagnosticPlayerMessage(endFileJson)}",
                            )
                            latestOnSnapshot.value(snapshot)
                            nowPlayingController?.syncPlayback(snapshot)
                            view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
                            if (endReason.equals("error", ignoreCase = true) &&
                                watchdogFailure.compareAndSet(false, true)
                            ) {
                                playbackDiagnostics.trace.record(PlaybackTraceEvent.ERROR)
                                Log.e(
                                    PLAYER_DIAGNOSTIC_TAG,
                                    "mpv_error attempt=${playbackDiagnostics.attempt} " +
                                        "fileError=${diagnosticPlayerMessage(fileError)}",
                                )
                                val logLine = errorLog.logLine()
                                val httpCode = mpvHttpStatusCode(logLine)
                                // MPV_ERROR_VO_INIT_FAILED, UNKNOWN_FORMAT and UNSUPPORTED.
                                // libmpv may expose only its stable English file_error field.
                                view.formatFailure = httpCode == null && (endCode in setOf(-15, -17, -18) ||
                                    fileError in setOf("video output initialization failed", "unrecognized file format", "unsupported file format"))
                                val codecContext = if (httpCode == null) {
                                    runCatching { mpvCodecContextLine(view.mpv, logLine.orEmpty()) }.getOrNull()
                                } else {
                                    null
                                }
                                latestOnError.value(
                                    mpvErrorMessage(
                                        fileError = fileError,
                                        logLine = logLine,
                                        codecContext = codecContext,
                                        fallback = getString(Res.string.player_unable_to_play_stream),
                                        httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                                        statusExplanation = if (httpCode == null) {
                                            mpvNonHttpExplanationText(fileError, logLine)
                                        } else {
                                            ""
                                        },
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        val logObserver = object : MPV.LogObserver {
            override fun logMessage(prefix: String, level: Int, text: String) {
                Log.w(
                    PLAYER_DIAGNOSTIC_TAG,
                    "mpv_log level=$level prefix=${diagnosticPlayerMessage(prefix)} " +
                        "message=${diagnosticPlayerMessage(text)}",
                )
                errorLog.onLog(prefix, level, text)
            }
        }
        view.mpv.addObserver(observer)
        view.mpv.addLogObserver(logObserver)
        onDispose {
            observing.set(false)
            requests.close()
            snapshots.cancel()
            view.mpv.removeObserver(observer)
            view.mpv.removeLogObserver(logObserver)
        }
    }

    DisposableEffect(playerViewRef) {
        val view = playerViewRef ?: return@DisposableEffect onDispose {}
        PlayerPictureInPictureManager.registerPausePlaybackCallback {
            view.setPaused(true)
        }
        PlayerPictureInPictureManager.registerTogglePlaybackCallback {
            coroutineScope.launch {
                val snapshot = view.snapshot()
                if (!mpvPaused.get()) {
                    view.setPaused(true)
                } else {
                    if (snapshot.isEnded) {
                        view.seekToMs(0L)
                    }
                    view.setPaused(false)
                }
            }
        }
        onDispose {
            PlayerPictureInPictureManager.registerPausePlaybackCallback(null)
            PlayerPictureInPictureManager.registerTogglePlaybackCallback(null)
            view.keepScreenOn = false
        }
    }

    LaunchedEffect(playerViewRef, sourceUrl, sourceAudioUrl, sanitizedSourceHeaders, externalSubtitles) {
        val view = playerViewRef ?: return@LaunchedEffect
        watchdogFailure.set(false)
        if (!hardwareDecodingEnabled) session.trace.detail(PlaybackTraceEvent.DECODER, "MPV • hwdec=no")
        playbackDiagnostics.attempt += 1
        playbackDiagnostics.prepareStartedAtMs = SystemClock.elapsedRealtime()
        Log.i(
            PLAYER_DIAGNOSTIC_TAG,
            "mpv_prepare_begin attempt=${playbackDiagnostics.attempt} " +
                "source=${diagnosticPlaybackSource(sourceUrl)} audioSource=${!sourceAudioUrl.isNullOrBlank()}",
        )
        val snapshot = PlayerPlaybackSnapshot()
        latestOnSnapshot.value(snapshot)
        nowPlayingController?.syncPlayback(snapshot)
        view.loadSource(
            sourceUrl = sourceUrl,
            sourceAudioUrl = sourceAudioUrl,
            requestHeaders = sanitizedSourceHeaders,
            externalSubtitles = externalSubtitles,
            playWhenReady = latestPlayWhenReady.value,
            startPositionMs = startPositionMs,
            startFraction = startFraction,
        )
    }

    LaunchedEffect(playerViewRef, playWhenReady) {
        val view = playerViewRef ?: return@LaunchedEffect
        view.setPaused(!latestPlayWhenReady.value)
        val snapshot = view.snapshot()
        // The native dispatcher can resume a Compose test continuation off the
        // ViewRoot thread. Publish this first poll like all subsequent polls.
        withContext(Dispatchers.Main.immediate) {
            if (view !== playerViewRef) return@withContext
            view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
            latestOnSnapshot.value(snapshot)
            nowPlayingController?.syncPlayback(snapshot)
        }
    }

    LaunchedEffect(playerViewRef, resizeMode) {
        playerViewRef?.applyResizeMode(resizeMode)
    }

    LaunchedEffect(playerViewRef, sourceUrl, sourceAudioUrl, sanitizedSourceHeaders, externalSubtitles) {
        val view = playerViewRef ?: return@LaunchedEffect
        onControllerReady(
            autoSyncCoordinator.wrap( // AutoSync hook
                view.controller(context, nowPlayingController, session.transport, session.trace),
                view::replaceExternalSubtitle,
            ),
        )
    }

    LaunchedEffect(playerViewRef) {
        val view = playerViewRef ?: return@LaunchedEffect
        launch(Dispatchers.Default) {
            var reported = false
            while (isActive) {
                delay(1000L)
                val blocked = SystemClock.elapsedRealtime() - view.lastNativePoll >= 3000
                if (blocked && !reported && view.hasReadySurface()) {
                    playbackDiagnostics.trace.detail(PlaybackTraceEvent.BUFFERING, "MPV • sem leitura nativa por 3 s")
                    if (Log.isLoggable("MpvTrial", Log.DEBUG)) Log.i("MpvTrial", "dispatcher=blocked")
                }
                reported = blocked
            }
        }
        // Poll on a wall-clock dispatcher, independent of UI frames and animation pauses.
        launch(Dispatchers.Default) {
            var reportedCompatibility = false
            while (isActive) {
                if (view.compatibilityOutput && !reportedCompatibility) {
                    playbackDiagnostics.trace.detail(PlaybackTraceEvent.DECODER, "MPV • GPU Next → GPU • início parado")
                    reportedCompatibility = true
                }
                // The native observer can miss the initial cue when sid and codec change together.
                if (view.subtitleStyle.usesStyledOverlay) view.updateStyledSubtitle()
                val snapshot = view.snapshot(measureTerminal)
                if (snapshot.isPlaying && snapshot.positionMs > 0L)
                    playbackDiagnostics.trace.record(PlaybackTraceEvent.POSITION_ADVANCES, snapshot.positionMs)
                if (snapshot.isPlaying && snapshot.audioPtsMs != null && snapshot.audioPtsMs > 0)
                    playbackDiagnostics.trace.record(PlaybackTraceEvent.AUDIO_ADVANCES, snapshot.positionMs)
                withContext(Dispatchers.Main.immediate) {
                    latestOnSnapshot.value(snapshot)
                    nowPlayingController?.syncPlayback(snapshot)
                    view.keepScreenOn = snapshot.isPlaying || snapshot.isLoading
                }
                delay(when {
                    measureTerminal && snapshot.durationMs > 0 && snapshot.durationMs - snapshot.positionMs in 0..3500L -> 50L
                    snapshot.isOpening -> 125L
                    !snapshot.isPlaying && !snapshot.isLoading && mpvPaused.get() -> 750L
                    else -> 250L
                })
            }
        }
    }

    LaunchedEffect(playerViewRef, sourceUrl, sourceAudioUrl, sanitizedSourceHeaders) {
        val view = playerViewRef ?: return@LaunchedEffect
        val limits = MpvStartupWatchdogPolicy.limitsFor(
            url = sourceUrl,
            usenetSession = isLoopbackPlaybackSource(sourceUrl),
        )
        var counters = MpvStartupWatchdogPolicy.Counters()
        var previousCacheSeconds = 0.0
        var attemptId = view.startupAttemptId()
        while (isActive) {
            // The Compose frame clock may advance while Android is still creating a
            // Surface. Only count real elapsed intervals against the startup budget.
            withContext(Dispatchers.Default) { delay(MpvStartupWatchdogPolicy.POLL_INTERVAL_MS) }
            val observedAttempt = view.startupAttemptId()
            if (observedAttempt != attemptId) {
                attemptId = observedAttempt
                counters = MpvStartupWatchdogPolicy.Counters()
                previousCacheSeconds = 0.0
            }
            val enabled = sourceUrl.isNotBlank() && !view.hasLoadedFile() && !watchdogFailure.get() &&
                latestPlayWhenReady.value && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            val waitingForSurface = !view.hasReadySurface()
            val cacheSeconds = if (enabled && !waitingForSurface) view.startupCacheSeconds else 0.0
            val step = MpvStartupWatchdogPolicy.step(
                MpvStartupWatchdogPolicy.Input(
                    enabled = enabled,
                    waitingForSurface = waitingForSurface,
                    idleActive = view.startupIdle,
                    cacheProgressing = MpvStartupWatchdogPolicy.cacheIsProgressing(previousCacheSeconds, cacheSeconds),
                    counters = counters,
                    limits = limits,
                ),
            )
            previousCacheSeconds = maxOf(previousCacheSeconds, cacheSeconds)
            counters = step.counters
            if (step.action == MpvStartupWatchdogPolicy.Action.Continue ||
                view.startupAttemptId() != attemptId || view.hasLoadedFile() ||
                !watchdogFailure.compareAndSet(false, true)
            ) continue

            playbackDiagnostics.trace.record(PlaybackTraceEvent.ERROR)
            if (Log.isLoggable("MpvTrial", Log.DEBUG))
                Log.i("MpvTrial", "stage=watchdog reason=${step.action} attempt=$attemptId")
            view.stopStartup(attemptId)
            val ticks = if (step.action == MpvStartupWatchdogPolicy.Action.StallTimeout) {
                limits.stallTicks
            } else {
                limits.absoluteTicks
            }
            val seconds = (ticks * MpvStartupWatchdogPolicy.POLL_INTERVAL_MS / 1000).toInt()
            val message = when (step.action) {
                MpvStartupWatchdogPolicy.Action.SurfaceTimeout -> getString(Res.string.player_error_mpv_unavailable)
                MpvStartupWatchdogPolicy.Action.IdleError -> getString(Res.string.player_unable_to_play_stream)
                else -> getString(Res.string.player_error_source_startup_timeout, seconds)
            }
            latestOnError.value(message)
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                NuvioLibmpvView(
                    context = viewContext,
                    videoOutput = videoOutput,
                    hardwareDecodingEnabled = hardwareDecodingEnabled,
                    yuv420pEnabled = yuv420pEnabled,
                ).apply {
                    layoutParams = android.view.ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    keepScreenOn = false
                    runCatching {
                        MpvAssets.ensure(viewContext)
                        initialize(viewContext.filesDir.path, viewContext.cacheDir.path)
                    }.onFailure { error ->
                        Log.e(TAG, "Failed to initialize libmpv", error)
                        latestOnError.value(error.localizedMessage ?: "libmpv unavailable")
                    }
                    playerViewRef = this
                }
            },
            update = { view ->
                playerViewRef = view
                view.applyResizeMode(resizeMode)
            },
            onRelease = { view ->
                if (playerViewRef === view) playerViewRef = null
                view.releaseMpv()
            },
        )
        playerViewRef?.let { view ->
            val cues = view.subtitleCues
            LocalMpvCueProbe.current?.let { observe -> SideEffect { observe(cues) } }
            StyledSubtitleOverlay(cues, view.subtitleStyle)
        }
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

private object MpvAssets {
    @Volatile var ready = false
        private set

    @Synchronized fun ensure(context: Context) {
        if (ready) return
        Utils.copyAssets(context.applicationContext)
        ready = true
    }
}

private class NuvioLibmpvView(
    context: Context,
    videoOutput: AndroidLibmpvVideoOutput,
    private val hardwareDecodingEnabled: Boolean,
    private val yuv420pEnabled: Boolean,
) : MpvSurfaceView(context, videoOutput.mpvValue), MpvAudioSyncHost {
    @Volatile private var requestedPause = true
    @Volatile var lastNativePoll = SystemClock.elapsedRealtime()
        private set
    private var openingClock = MpvOpeningClock()
    @Volatile var compatibilityOutput = false
        private set
    private var currentSourceUrl: String? = null
    private var currentSourceAudioUrl: String? = null
    private var currentRequestHeaders: Map<String, String> = emptyMap()
    private var currentExternalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle> = emptyList()
    @Volatile
    private var latestSnapshot = PlayerPlaybackSnapshot()
    /** mpv has opened the current file and read its tracks. */
    @Volatile
    private var fileLoaded = false
    @Volatile var formatFailure = false
    private val startupAttempt = AtomicInteger()
    @Volatile var startupIdle = false
    @Volatile var startupCacheSeconds = 0.0
    @Volatile
    private var latestAudioTracks: List<LibmpvTrack> = emptyList()
    @Volatile
    private var latestSubtitleTracks: List<LibmpvTrack> = emptyList()

    var subtitleCues by mutableStateOf(StyledSubtitleCues())
        private set
    var subtitleStyle by mutableStateOf(SubtitleStyleState.DEFAULT)
        private set
    private var appliedSubtitleStyle = SubtitleStyleState.DEFAULT
    private var styledSubtitleVisible = false
    private var appliedAssOverride: String? = null
    private var appliedAssScale = 1.0
    private var appliedAssBold: Boolean? = null
    private var appliedSubPos: Int? = null

    private var lastSubtitleText: String? = null
    private var lastSubtitleStyle: SubtitleStyleState? = null

    fun updateStyledSubtitle() {
        executeMpv {
            val codec = mpv.getPropertyString("current-tracks/sub/codec")?.takeIf { it.isNotBlank() }
                ?: latestSubtitleTracks.firstOrNull { it.isSelected }?.codec.orEmpty()
            val style = appliedSubtitleStyle
            val assOverride = SubtitleRendering.assOverride(codec, style.appearance.customizeAss, style.assScale)
            if (appliedAssOverride != assOverride) {
                mpv.setPropertyString("sub-ass-override", assOverride)
                appliedAssOverride = assOverride
            }
            val scale = if (assOverride == "scale") style.assScale else 1.0
            if (appliedAssScale != scale) {
                mpv.setPropertyDouble("sub-scale", scale)
                appliedAssScale = scale
            }
            val subPos = if (assOverride == "scale") 100 else (100 - style.bottomOffset / 10).coerceIn(0, 100)
            if (appliedSubPos != subPos) {
                mpv.setPropertyInt("sub-pos", subPos)
                appliedSubPos = subPos
            }
            val assBold = style.bold.takeIf { assOverride == "force" }
            if (appliedAssBold != assBold) {
                if (assBold == null) {
                    mpv.command("change-list", "sub-ass-style-overrides", "clr", "")
                } else {
                    mpv.command("change-list", "sub-ass-style-overrides", "set", if (assBold) "Bold=1" else "Bold=0")
                }
                appliedAssBold = assBold
            }
            val styled = style.usesStyledOverlay && SubtitleRendering.supportsTextOverlay(codec)
            if (styled != styledSubtitleVisible) {
                mpv.setPropertyBoolean("sub-visibility", !styled)
                styledSubtitleVisible = styled
            }
            val text = if (styled) {
                mpv.getPropertyString("sub-text/ass")?.takeIf { it.isNotBlank() }
                    ?: mpv.getPropertyString("sub-text").orEmpty()
            } else {
                ""
            }
            if (text == lastSubtitleText && style == lastSubtitleStyle) return@executeMpv
            val cues = parseMpvSubtitleText(text)
            lastSubtitleText = text
            lastSubtitleStyle = style
            post {
                if (!released.get()) {
                    subtitleCues = cues
                    subtitleStyle = style
                }
            }
        }
    }

    override fun initOptions() {
        mpv.command("apply-profile", "fast")
        mpv.setOptionString("hwdec", if (hardwareDecodingEnabled) "auto" else "no")
        if (yuv420pEnabled) {
            mpv.setOptionString("vf", "format=yuv420p")
        }
        mpv.setOptionString("msg-level", "all=warn")
        // Android has no youtube-dl, so mpv's fallback to it can only fail and bury the real error.
        mpv.setOptionString("ytdl", "no").logIfMpvError("ytdl")
        mpv.setOptionString("tls-verify", "yes")
        mpv.setOptionString("tls-ca-file", "${context.filesDir.path}/cacert.pem")
        val lowMemory = context.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true
        val ahead = if (lowMemory) 32 * 1024 * 1024 else libmpvCacheBytes()
        mpv.setOptionString("demuxer-max-bytes", ahead.toString()).logIfMpvError("demuxer-max-bytes")
        mpv.setOptionString("demuxer-max-back-bytes", (ahead / 4).toString()).logIfMpvError("demuxer-max-back-bytes")
        // Room above 100% for the player's amplification (+10 dB is about 316%).
        mpv.setOptionString("volume-max", "$LIBMPV_MAX_VOLUME_PERCENT").logIfMpvError("volume-max")
        mpv.setOptionString("vd-lavc-film-grain", "cpu")
        mpv.setOptionString("sub-ass-override", "no")
        // External tracks are attached explicitly on FILE_LOADED, never auto-scan siblings.
        mpv.setOptionString("sub-auto", "no")
        mpv.setOptionString("autoload-files", "no")
        mpv.setPropertyBoolean("keep-open", true)
        mpv.setPropertyBoolean("input-default-bindings", true)
        mpv.setPropertyBoolean("audio-fallback-to-null", true)
    }

    override fun observeProperties() {
        val props = mapOf(
            "pause" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "paused-for-cache" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "core-idle" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "idle-active" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "demuxer-cache-duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "eof-reached" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "seeking" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "cache-buffering-state" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "speed" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "track-list" to MPV.mpvFormat.MPV_FORMAT_NODE,
            "sid" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "current-tracks/sub/codec" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "sub-text" to MPV.mpvFormat.MPV_FORMAT_STRING,
        )
        props.forEach { (name, format) -> mpv.observeProperty(name, format) }
    }

    suspend fun loadSource(
        sourceUrl: String,
        sourceAudioUrl: String?,
        requestHeaders: Map<String, String>,
        externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
        playWhenReady: Boolean,
        startPositionMs: Long = 0L,
        startFraction: Float? = null,
    ) {
        stage("request")
        withOutput {
            if (!released.get()) {
                stage("dispatch")
                val sameSource =
                    currentSourceUrl == sourceUrl &&
                        currentSourceAudioUrl == sourceAudioUrl &&
                        currentRequestHeaders == requestHeaders &&
                        currentExternalSubtitles == externalSubtitles
                currentSourceUrl = sourceUrl
                currentSourceAudioUrl = sourceAudioUrl
                currentRequestHeaders = requestHeaders
                currentExternalSubtitles = externalSubtitles
                if (!sameSource) {
                    loadCurrentSourceNow(playWhenReady, startPositionMs, startFraction)
                } else {
                    applyRequestHeadersNow(requestHeaders)
                    setPausedNow(!playWhenReady)
                }
            }
        }
    }

    private fun loadCurrentSourceNow(
        playWhenReady: Boolean,
        startPositionMs: Long = 0L,
        startFraction: Float? = null,
    ) {
        val sourceUrl = currentSourceUrl ?: return
        openingClock = MpvOpeningClock()
        formatFailure = false
        startupIdle = false
        startupCacheSeconds = 0.0
        nextRateCheck = 0L
        startupAttempt.incrementAndGet()
        // libavformat has no per-hop consent callback in the bundled mpv bindings.
        // Restrict both AVIO and nested playlist loads, even in Always mode.
        val restriction = if (sourceUrl.startsWith("https://", ignoreCase = true)) "protocol_blacklist=http" else ""
        mpv.setPropertyString("stream-lavf-o", restriction).logIfMpvError("stream-lavf-o")
        mpv.setPropertyString("demuxer-lavf-o", restriction).logIfMpvError("demuxer-lavf-o")
        applyRequestHeadersNow(currentRequestHeaders)
        setPausedNow(!playWhenReady)
        mpv.setPropertyString("aid", "auto")
        fileLoaded = false
        stage("load")
        val startOption = mpvResumeOption(startPositionMs, startFraction)
        if (startOption != null) {
            mpv.command("loadfile", sourceUrl.toMpvSource(), "replace", "-1", startOption)
        } else {
            mpv.command("loadfile", sourceUrl.toMpvSource(), "replace")
        }
        currentSourceAudioUrl?.takeIf { it.isNotBlank() }?.let { sourceAudioUrl ->
            mpv.command("audio-add", sourceAudioUrl.toMpvSource(), "auto")
        }
        setPausedNow(!playWhenReady)
    }

    fun startupAttemptId(): Int = startupAttempt.get()

    fun hasLoadedFile(): Boolean = fileLoaded

    fun hasReadySurface(): Boolean = surfaceAttached && !released.get()

    fun stopStartup(expectedAttempt: Int) {
        executeMpv {
            if (startupAttempt.get() == expectedAttempt && !fileLoaded) mpv.command("stop")
        }
    }

    fun onFileStarted() {
        fileLoaded = false
    }

    fun onFileLoaded() {
        fileLoaded = true
        stage("loaded")
    }

    private var attachedFor = -1
    fun attachStartupSubtitles(attempt: Int) {
        executeMpv {
            if (attempt != startupAttempt.get() || !fileLoaded || attachedFor == attempt) return@executeMpv
            attachedFor = attempt
            if (Log.isLoggable("MpvTrial", Log.DEBUG)) Log.i("MpvTrial", "stage=attach")
            currentExternalSubtitles.forEach { subtitle ->
                // "cached" can select the last added track, overriding the initial choice.
                val flag = "auto"
                mpv.command("sub-add", subtitle.url.toMpvSource(), flag, subtitle.name ?: subtitle.language, subtitle.language)
            }
        }
    }

    private fun String.toMpvSource(): String =
        if (!startsWith("file:", ignoreCase = true)) {
            this
        } else {
            runCatching { File(URI(this)).absolutePath }.getOrDefault(this)
        }

    fun setPaused(paused: Boolean) {
        requestedPause = paused
        executeMpv { if (startupAttempt.get() > 0) setPausedNow(paused) }
    }

    fun seekToMs(positionMs: Long) {
        executeMpv {
            mpv.command("seek", (positionMs.coerceAtLeast(0L) / 1000.0).toString(), "absolute+exact")
        }
    }

    /** mpv lists the chapters of the loaded file itself. */
    suspend fun readChapters(): List<PlayerChapter> {
        if (released.get()) return emptyList()
        return runCatching {
            withContext(mpvDispatcher) {
                if (released.get()) return@withContext emptyList()
                val count = mpv.getPropertyInt("chapter-list/count") ?: 0
                (0 until count).mapNotNull { i ->
                    val seconds = mpv.getPropertyDouble("chapter-list/$i/time") ?: return@mapNotNull null
                    PlayerChapter(
                        startMs = (seconds * 1000.0).toLong(),
                        title = mpv.getPropertyString("chapter-list/$i/title")?.trim()?.takeIf { it.isNotBlank() },
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun snapshot(measure: Boolean = false): PlayerPlaybackSnapshot {
        // Before loadfile there are no tracks, clocks or frames to read. Avoid
        // queueing dozens of JNI calls ahead of the initial native load.
        if (released.get() || startupAttempt.get() == 0) return latestSnapshot
        return withContext(mpvDispatcher) {
            if (released.get()) {
                latestSnapshot
            } else {
                runCatching { readSnapshotNow() }
                    .onSuccess { sample ->
                        latestSnapshot = sample
                        if (measure && sample.durationMs > 0L && sample.durationMs - sample.positionMs in 0L..3500L) {
                            Log.w("NuvioFixture", "nativeEnd clock=${SystemClock.elapsedRealtime()} position=${sample.positionMs} " +
                                "audioSec=${sample.audioPtsMs?.div(1000.0)} videoSec=${mpv.getPropertyDouble("video-pts")} " +
                                "aid=${mpv.getPropertyInt("aid")} paused=${mpv.getPropertyBoolean("pause")} " +
                                "outputDrop=${sample.droppedFrames} decoderDrop=${mpv.getPropertyInt("decoder-frame-drop-count")} " +
                                "eof=${sample.isEnded} buffer=${sample.bufferedPositionMs}")
                        }
                    }
                    .getOrDefault(latestSnapshot)
            }
        }
    }

    suspend fun mediaInfo(): PlayerMediaInfo {
        if (released.get()) return PlayerMediaInfo()
        return withContext(mpvDispatcher) {
            if (released.get()) {
                PlayerMediaInfo()
            } else {
                runCatching { mpvMediaInfo(mpv::getPropertyString) }.getOrDefault(PlayerMediaInfo())
            }
        }
    }

    private var nextRateCheck = 0L

    private fun readSnapshotNow(): PlayerPlaybackSnapshot {
        lastNativePoll = SystemClock.elapsedRealtime()
        val paused = mpv.getPropertyBoolean("pause") ?: true
        val pausedForCache = mpv.getPropertyBoolean("paused-for-cache") ?: false
        val idle = mpv.getPropertyBoolean("core-idle") ?: false
        val ended = mpv.getPropertyBoolean("eof-reached") ?: false
        val seeking = mpv.getPropertyBoolean("seeking") ?: false
        val cacheBufferingState = mpv.getPropertyInt("cache-buffering-state")
        val durationMs = mpv.getPropertyDouble("duration").toMillis()
        // Take one native audio reading per poll. During EOF teardown a second read
        // may already be unavailable even when the position was derived from valid PTS.
        val audioPtsSec = mpv.getPropertyDouble("audio-pts")?.takeIf { it.isFinite() }
        val positionMs = mpv.getPropertyDouble("time-pos")
            ?.let { timePos ->
                mpvPlaybackPositionSec(
                    timePosSec = timePos,
                    audioPtsSec = audioPtsSec,
                    seeking = seeking,
                    audioDelaySec = mpv.getPropertyDouble("audio-delay") ?: 0.0,
                )
            }
            .toMillis()
        if (android.util.Log.isLoggable("MpvTrial", android.util.Log.DEBUG)) {
            Log.i("MpvTrial", "compat=$compatibilityOutput clock=$positionMs pause=$paused cache=$pausedForCache idle=$idle loaded=$fileLoaded " +
                "surface=${hasReadySurface()} requested=$requestedPause seeking=$seeking selected=${latestSubtitleTracks.any { it.isSelected }} audio=$audioPtsSec video=${mpv.getPropertyDouble("video-pts")}")
        }
        val cachePositionMs = mpv.getPropertyDouble("demuxer-cache-time").toMillis()
        if (fileLoaded && !paused && !seeking && lastNativePoll >= nextRateCheck) {
            val fps = mpv.getPropertyDouble("container-fps")
            val speed = mpv.getPropertyDouble("speed") ?: 1.0
            hintVideoRate(playbackFrameRate(fps, speed))
            nextRateCheck = lastNativePoll + if (fps == null) 1_000L else 5_000L
        }
        val isCacheBuffering = cacheBufferingState != null && cacheBufferingState in 0 until 100
        val isLoading = pausedForCache ||
            (!paused && !ended && (seeking || isCacheBuffering || (idle && durationMs <= 0L)))
        val videoWidth = mpv.getPropertyInt("video-out-params/dw")
            ?: mpv.getPropertyInt("video-params/dw")
            ?: 0
        val videoHeight = mpv.getPropertyInt("video-out-params/dh")
            ?: mpv.getPropertyInt("video-params/dh")
            ?: 0
        // A first-frame stall also occurs with subtitles off and after a resume.
        // Require an unchanged native clock, not an unchanged Compose state or loading position.
        val estimated = mpv.getPropertyInt("estimated-frame-number")
        if (!compatibilityOutput && openingClock.needsCompatibilityOutput(
                SystemClock.elapsedRealtime(), positionMs, frame = estimated,
                ready = fileLoaded && hasReadySurface() && !requestedPause && !paused && !ended &&
                    !seeking && !pausedForCache && !startupIdle && videoWidth > 0 && videoHeight > 0 &&
                    (currentSourceUrl?.startsWith("file:") == true || (!idle && !isCacheBuffering &&
                        (durationMs > 0 || cachePositionMs > positionMs + 1000))),
            ) && tryCompatibilityOutput()
        ) {
            compatibilityOutput = true
            Log.i(PLAYER_DIAGNOSTIC_TAG, "mpv_output=gpu reason=stalled_opening positionMs=$positionMs")
            if (mpv.getPropertyBoolean("seekable") == true) {
                mpv.command("seek", (positionMs / 1000.0).toString(), "absolute+exact")
            }
        }
        return PlayerPlaybackSnapshot(
            isLoading = isLoading,
            isOpening = !fileLoaded,
            isPlaying = !paused && !isLoading && !idle && !ended,
            isEnded = ended,
            durationMs = durationMs,
            positionMs = positionMs,
            bufferedPositionMs = maxOf(positionMs, cachePositionMs),
            playbackSpeed = (mpv.getPropertyDouble("speed") ?: 1.0).toFloat(),
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            droppedFrames = mpv.getPropertyInt("frame-drop-count") ?: -1,
            audioPtsMs = audioPtsSec?.let { (it * 1000).toLong() },
            estimatedFrame = estimated,
            softwareVideo = mpv.getPropertyString("hwdec-current") == "no",
        )
    }

    fun applyResizeMode(resizeMode: PlayerResizeMode) {
        executeMpv {
            when (resizeMode) {
                PlayerResizeMode.Fit -> {
                    mpv.setPropertyDouble("panscan", 0.0)
                    mpv.setPropertyString("video-aspect-override", "no")
                }
                PlayerResizeMode.Fill -> {
                    mpv.setPropertyDouble("panscan", 1.0)
                    mpv.setPropertyString("video-aspect-override", "no")
                }
                PlayerResizeMode.Zoom -> {
                    mpv.setPropertyDouble("panscan", 0.5)
                    mpv.setPropertyString("video-aspect-override", "no")
                }
            }
        }
    }

    fun seekByMs(offsetMs: Long) {
        executeMpv {
            mpv.command("seek", (offsetMs / 1000.0).toString(), "relative")
        }
    }

    fun controller(
        context: Context,
        nowPlayingController: AndroidPlayerNowPlayingController?,
        transport: MpvSessionTransport?,
        trace: PlaybackTraceHandle,
    ): PlayerEngineController =
        object : PlayerEngineController {
            override fun recordEngineEvent(reason: String) = trace.detail(PlaybackTraceEvent.RECOVERY, reason)
            override val playbackEngine = AndroidPlaybackEngine.Libmpv
            override fun canReadContent(url: String) = context.hasPlaybackGrant(url)
            override val failedOnMediaFormat get() = formatFailure || transport?.unsupportedManifest == true

            override fun play() = setPaused(false)

            override fun pause() = setPaused(true)

            override fun seekTo(positionMs: Long) = this@NuvioLibmpvView.seekToMs(positionMs)

            override fun seekBy(offsetMs: Long) = this@NuvioLibmpvView.seekByMs(offsetMs)

            override suspend fun getChapters(): List<PlayerChapter> = this@NuvioLibmpvView.readChapters()

            override fun retry() {
                executeMpv { loadCurrentSourceNow(playWhenReady = true) }
            }

            override suspend fun getMediaInfo(): PlayerMediaInfo = mediaInfo()

            override fun setPlaybackSpeed(speed: Float) {
                executeMpv {
                    mpv.setPropertyDouble("speed", speed.coerceIn(0.25f, 4f).toDouble())
                }
            }

            override fun updateNowPlayingMetadata(info: PlayerNowPlayingInfo) {
                nowPlayingController?.updateMetadata(info)
            }

            override fun clearNowPlayingInfo() {
                nowPlayingController?.clear()
            }

            override fun setMuted(muted: Boolean) {
                executeMpv { mpv.setPropertyBoolean("mute", muted) }
            }

            override fun getAudioTracks(): List<AudioTrack> =
                latestAudioTracks.mapIndexed { index, track ->
                    AudioTrack(
                        index = index,
                        id = track.id.toString(),
                        label = track.label,
                        language = track.language,
                        isSelected = track.isSelected,
                    )
                }

            override fun getSubtitleTracks(): List<SubtitleTrack> =
                latestSubtitleTracks.mapIndexed { index, track ->
                    SubtitleTrack(
                        index = index,
                        id = track.id.toString(),
                        label = track.label,
                        language = track.language,
                        isSelected = track.isSelected,
                        isForced = track.isForced,
                        formatBadge = track.formatBadge,
                    )
                }

            override fun selectAudioTrack(index: Int) {
                if (index < 0) {
                    executeMpv { mpv.setPropertyString("aid", "no") }
                } else {
                    latestAudioTracks.getOrNull(index)?.let { track ->
                        executeMpv { mpv.setPropertyInt("aid", track.id) }
                    }
                }
            }

            override fun applyAudioLanguagePreferences(languages: List<String>) {
                executeMpv {
                    mpv.setPropertyString("alang", languages.joinToString(","))
                    mpv.getPropertyString("aid")?.takeIf { it.toIntOrNull() != null }?.let { currentId ->
                        mpv.setPropertyString("aid", currentId)
                    }
                    mpv.setPropertyString("aid", "auto")
                }
            }

            override fun selectSubtitleTrack(index: Int) {
                if (index < 0) {
                    executeMpv { mpv.setPropertyString("sid", "no") }
                } else {
                    latestSubtitleTracks.getOrNull(index)?.let { track ->
                        executeMpv {
                            if (Log.isLoggable("MpvTrial", Log.DEBUG)) Log.i("MpvTrial", "stage=select")
                            if (mpv.getPropertyInt("sid") != track.id) mpv.setPropertyString("sid", track.id.toString())
                            if (Log.isLoggable("MpvTrial", Log.DEBUG)) Log.i("MpvTrial", "stage=selected")
                        }
                    }
                }
            }

            override fun setSubtitleUri(url: String) {
                executeMpv {
                    val scoped = if (remoteMedia(url) && transport != null) transport.register(url, emptyMap()) else url
                    mpv.command("sub-add", scoped, "select")
                }
            }

            override fun clearExternalSubtitle() {
                executeMpv { mpv.setPropertyString("sid", "no") }
            }

            override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
                selectSubtitleTrack(trackIndex)
            }

            override fun applySubtitlePreferences(
                preferredLanguage: String,
                secondaryPreferredLanguage: String?,
                useForcedSubtitles: Boolean,
                autoSelectionApplied: Boolean,
                hasActiveSubtitle: Boolean,
                useCustomSubtitles: Boolean,
            ) {
                if ((hasActiveSubtitle || useCustomSubtitles) && autoSelectionApplied) {
                    return
                }
                val languages = listOfNotNull(
                    preferredLanguage.takeIf { language ->
                        language.isNotBlank() &&
                            !language.equals(SubtitleLanguageOption.NONE, ignoreCase = true) &&
                            !language.equals(SubtitleLanguageOption.FORCED, ignoreCase = true)
                    },
                    secondaryPreferredLanguage?.takeIf { language ->
                        language.isNotBlank() &&
                            !language.equals(SubtitleLanguageOption.NONE, ignoreCase = true) &&
                            !language.equals(SubtitleLanguageOption.FORCED, ignoreCase = true)
                    },
                )
                executeMpv {
                    if (languages.isEmpty()) {
                        mpv.setPropertyString("sid", "no")
                    } else {
                        mpv.setPropertyString("slang", languages.joinToString(","))
                    }
                }
            }

            override fun applySubtitleStyle(style: SubtitleStyleState) {
                executeMpv {
                    appliedSubtitleStyle = style
                    mpv.setPropertyString("sub-color", style.textColor.toMpvColor())
                    mpv.setPropertyString("sub-back-color", style.backgroundColor.toMpvColor())
                    mpv.setPropertyString("sub-outline-color", style.outlineColor.toMpvColor())
                    mpv.setPropertyString("sub-border-color", style.outlineColor.toMpvColor())
                    mpv.setPropertyString("sub-border-style", style.toMpvSubtitleBorderStyle())
                    mpv.setPropertyString("sub-bold", if (style.bold) "yes" else "no")
                    mpv.setPropertyInt("sub-font-size", style.toMpvSubtitleFontSize())
                    mpv.setPropertyInt("sub-outline-size", style.toMpvSubtitleOutlineSize())
                    mpv.setPropertyInt("sub-border-size", style.toMpvSubtitleOutlineSize())
                    mpv.setPropertyBoolean("sub-filter-sdh", style.stripSdh)
                    mpv.setPropertyBoolean("sub-filter-sdh-harder", style.stripSdh)
                    updateStyledSubtitle()
                }
            }

            override fun setSubtitleDelayMs(delayMs: Int) {
                executeMpv {
                    mpv.setPropertyDouble(
                        "sub-delay",
                        delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS) / 1000.0,
                    )
                }
            }

            override val supportsAssStyleCustomization = true

            override val rendersAssNatively = true

            override val supportsAudioDelay = true

            override fun setAudioDelayMs(delayMs: Int) {
                executeMpv {
                    mpv.setPropertyDouble(
                        "audio-delay",
                        delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS) / 1000.0,
                    )
                }
            }

            override val supportsAudioAmplification = true

            override fun setAudioAmplificationDb(db: Int) {
                executeMpv {
                    mpv.setPropertyDouble("volume", 100.0 * audioAmplificationGain(db))
                }
            }
        }

    /**
     * Loads the local subtitle file at [path] in place of the external track loaded from
     * [replacedUrl], under that track's label and language. Earlier AutoSync copies are dropped too.
     */
    fun replaceExternalSubtitle(replacedUrl: String, path: String) {
        executeMpv {
            fun externalSubtitleTracks() = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
                .filter { node -> node.nodeString("type") == "sub" && node.nodeBoolean("external") == true }

            val replacedSource = replacedUrl.toMpvSource()
            val earlierCopyPrefix = "${path.substringBeforeLast('/')}/$LIBMPV_AUTOSYNC_FILE_PREFIX"
            val replaced = externalSubtitleTracks()
                .lastOrNull { node -> node.nodeString("external-filename") == replacedSource }
            val title = replaced?.let { node ->
                node.nodeString("title") ?: node.nodeString("external-filename")?.substringAfterLast('/')
            }
            val language = replaced?.nodeString("lang")
            when {
                title != null && language != null -> mpv.command("sub-add", path, "cached", title, language)
                title != null -> mpv.command("sub-add", path, "cached", title)
                else -> mpv.command("sub-add", path, "cached")
            }
            externalSubtitleTracks()
                .filter { node ->
                    val filename = node.nodeString("external-filename") ?: return@filter false
                    filename != path &&
                        (filename == replacedSource || filename.startsWith(earlierCopyPrefix))
                }
                .mapNotNull { node -> node.nodeInt("id") }
                .forEach { id -> mpv.command("sub-remove", id.toString()) }
        }
    }

    override fun currentPlaybackSnapshot(): PlayerPlaybackSnapshot = latestSnapshot

    override fun selectedAudioLanguage(): String? =
        latestAudioTracks.firstOrNull { it.isSelected }?.language

    fun setSubtitleDelayMs(delayMs: Int) {
        executeMpv {
            mpv.setPropertyDouble(
                "sub-delay",
                delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS) / 1000.0,
            )
        }
    }

    /**
     * Adds [path] (a retimed copy of a subtitle) as a new external track and selects it, then
     * removes [replaceTrackId], an earlier copy, so repeated retiming doesn't pile up tracks.
     * Returns the new track's id, or null when it could not be added.
     */
    override suspend fun replaceAudioSyncSubtitle(
        replacedUrl: String?,
        path: String,
        title: String?,
        language: String?,
        replaceTrackId: Int?,
    ): Int? {
        if (released.get() || path.isBlank()) return null
        return withContext(mpvDispatcher) {
            if (released.get()) return@withContext null
            runCatching {
                fun externalSubtitleTracks() = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
                    .filter { node -> node.nodeString("type") == "sub" && node.nodeBoolean("external") == true }

                val wasPaused = mpv.getPropertyBoolean("pause") ?: false
                val replacedSource = replacedUrl?.toMpvSource()
                val replaced = replacedSource?.let { source ->
                    externalSubtitleTracks()
                        .lastOrNull { node -> node.nodeString("external-filename") == source }
                }
                val safeTitle = title?.takeIf { it.isNotBlank() }
                    ?: replaced?.let { node ->
                        node.nodeString("title") ?: node.nodeString("external-filename")?.substringAfterLast('/')
                    }
                val safeLanguage = language?.takeIf { it.isNotBlank() } ?: replaced?.nodeString("lang")
                when {
                    safeTitle != null && safeLanguage != null ->
                        mpv.command("sub-add", path, "select", safeTitle, safeLanguage)
                    safeTitle != null -> mpv.command("sub-add", path, "select", safeTitle)
                    else -> mpv.command("sub-add", path, "select")
                }
                mpv.setPropertyBoolean("sub-visibility", !styledSubtitleVisible)
                val added = mpv.getPropertyString("sid")?.toIntOrNull()
                if (replaceTrackId != null && replaceTrackId != added) {
                    runCatching { mpv.command("sub-remove", replaceTrackId.toString()) }
                }
                // Drop the original URL track so libmpv's track-list doesn't show a duplicate entry.
                if (replacedSource != null) {
                    externalSubtitleTracks()
                        .filter { node ->
                            val id = node.nodeInt("id") ?: return@filter false
                            val filename = node.nodeString("external-filename") ?: return@filter false
                            id != added && filename == replacedSource
                        }
                        .mapNotNull { node -> node.nodeInt("id") }
                        .forEach { id -> runCatching { mpv.command("sub-remove", id.toString()) } }
                }
                if (!wasPaused) mpv.setPropertyBoolean("pause", false)
                latestAudioTracks = extractLibmpvTracks(context, type = "audio")
                latestSubtitleTracks = extractLibmpvTracks(context, type = "sub")
                updateStyledSubtitle()
                added
            }.getOrElse {
                Log.w(TAG, "Failed to replace audio-synced external subtitle: ${it.message}")
                null
            }
        }
    }

    override suspend fun restoreOriginalAudioSyncSubtitle(
        trackId: Int,
        originalUrl: String?,
        title: String?,
        language: String?,
    ) {
        if (released.get()) return
        withContext(mpvDispatcher) {
            if (released.get()) return@withContext
            runCatching {
                if (originalUrl != null && mpv.getPropertyString("sid")?.toIntOrNull() == trackId) {
                    val safeTitle = title?.takeIf { it.isNotBlank() }
                    val safeLanguage = language?.takeIf { it.isNotBlank() }
                    val source = originalUrl.toMpvSource()
                    when {
                        safeTitle != null && safeLanguage != null ->
                            mpv.command("sub-add", source, "select", safeTitle, safeLanguage)
                        safeTitle != null -> mpv.command("sub-add", source, "select", safeTitle)
                        else -> mpv.command("sub-add", source, "select")
                    }
                    mpv.setPropertyBoolean("sub-visibility", !styledSubtitleVisible)
                }
                mpv.command("sub-remove", trackId.toString())
                latestAudioTracks = extractLibmpvTracks(context, type = "audio")
                latestSubtitleTracks = extractLibmpvTracks(context, type = "sub")
                updateStyledSubtitle()
            }.onFailure {
                Log.w(TAG, "Failed to restore original external subtitle: ${it.message}")
            }
        }
    }

    fun refreshTracks(context: Context) {
        executeMpv {
            latestAudioTracks = extractLibmpvTracks(context, type = "audio")
            latestSubtitleTracks = extractLibmpvTracks(context, type = "sub")
        }
    }

    private fun setPausedNow(paused: Boolean) {
        requestedPause = paused
        runCatching { mpv.setPropertyBoolean("pause", paused) }
    }

    private fun applyRequestHeadersNow(headers: Map<String, String>) {
        val public = nativeMpvHeaders(headers)
        val userAgent = public.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        mpv.setPropertyString("user-agent", userAgent ?: PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
        val serialized = public
            .filterKeys { !it.equals("User-Agent", ignoreCase = true) }
            .map { (key, value) -> "${key}: ${value.replace(",", "\\,")}" }
            .joinToString(",")
        mpv.setPropertyString("http-header-fields", serialized)
    }

    private fun extractLibmpvTracks(context: Context, type: String): List<LibmpvTrack> {
        val nodes = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
        return nodes
            .filter { node -> node.nodeString("type") == type }
            .mapIndexedNotNull { index, node ->
                val id = node.nodeInt("id") ?: return@mapIndexedNotNull null
                val codec = node.nodeString("codec")
                val isSubtitle = type == "sub"
                val rawLabel = node.nodeString("title")
                    ?: node.nodeString("external-filename")?.substringAfterLast('/')
                    ?: codec.takeUnless { isSubtitle }
                val language = node.nodeString("lang") ?: normalizeLanguageCode(rawLabel)
                val languageLabel = language.takeIf { isSubtitle }?.let(::languageLabelResForCode)
                val label = rawLabel?.takeIf { it.isNotBlank() }
                    ?: languageLabel?.let { runBlocking { getString(it) } }
                    ?: runBlocking { getString(Res.string.compose_player_track_number, index + 1) }
                LibmpvTrack(
                    id = id,
                    label = label,
                    language = language,
                    isSelected = node.nodeBoolean("selected") ?: false,
                    isForced = inferForcedSubtitleTrack(
                        label = label,
                        language = language,
                        trackId = id.toString(),
                        hasForcedSelectionFlag = node.nodeBoolean("forced") ?: false,
                    ),
                    codec = codec,
                    formatBadge = if (isSubtitle) subtitleFormatBadgeForCodec(codec) else null,
                )
            }
    }
}

private data class LibmpvTrack(
    val codec: String?,
    val id: Int,
    val label: String,
    val language: String?,
    val isSelected: Boolean,
    val isForced: Boolean,
    val formatBadge: SubtitleFormatBadge?,
)

private const val LIBMPV_MAX_VOLUME_PERCENT = 400

internal fun playbackFrameRate(fps: Double?, speed: Double): Float {
    if (fps == null || fps !in 10.0..120.0 || speed !in 0.25..4.0) return 0f
    return (fps * speed).takeIf { it in 10.0..120.0 }?.toFloat() ?: 0f
}

private fun libmpvCacheBytes(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) 64 * 1024 * 1024 else 32 * 1024 * 1024

private fun Int.logIfMpvError(option: String) {
    if (this < 0) Log.w(TAG, "libmpv option failed: $option status=$this")
}

private fun Double?.toMillis(): Long =
    this?.takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000.0).toLong() } ?: 0L

private fun MPVNode.nodeString(key: String): String? =
    runCatching { this[key]?.asString() }.getOrNull()?.takeIf { it.isNotBlank() }

private fun MPVNode.nodeInt(key: String): Int? =
    runCatching { this[key]?.asInt()?.toInt() }.getOrNull()

private fun MPVNode.nodeBoolean(key: String): Boolean? =
    runCatching { this[key]?.asBoolean() }.getOrNull()

private fun androidx.compose.ui.graphics.Color.toMpvColor(): String {
    val argb = toArgb()
    val alpha = (argb ushr 24) and 0xff
    val red = (argb shr 16) and 0xff
    val green = (argb shr 8) and 0xff
    val blue = argb and 0xff
    return "#%02X%02X%02X%02X".format(alpha, red, green, blue)
}

private fun androidx.compose.ui.graphics.Color.alphaByte(): Int =
    (toArgb() ushr 24) and 0xff

private fun SubtitleStyleState.toMpvSubtitleFontSize(): Int =
    (fontSizeSp * MPV_SUBTITLE_FONT_SIZE_SCALE).toInt().coerceIn(
        MPV_SUBTITLE_FONT_SIZE_MIN,
        MPV_SUBTITLE_FONT_SIZE_MAX,
    )

private fun SubtitleStyleState.toMpvSubtitleOutlineSize(): Int =
    if (!outlineEnabled) 0 else (outlineWidth * MPV_SUBTITLE_OUTLINE_SIZE_SCALE).toInt().coerceAtLeast(1)

private fun SubtitleStyleState.toMpvSubtitleBorderStyle(): String =
    if (outlineEnabled) {
        "outline-and-shadow"
    } else if (backgroundColor.alphaByte() > 0) {
        "opaque-box"
    } else {
        "outline-and-shadow"
    }

private const val MPV_SUBTITLE_FONT_SIZE_SCALE = 55.0 / 18.0
private const val MPV_SUBTITLE_FONT_SIZE_MIN = 36
private const val MPV_SUBTITLE_FONT_SIZE_MAX = 183
private const val MPV_SUBTITLE_OUTLINE_SIZE_SCALE = 1.5

private fun ExoPlayer.snapshot(): PlayerPlaybackSnapshot {
    val (videoWidth, videoHeight) = videoDimensions()
    val isLoading = playbackState == Player.STATE_IDLE || playbackState == Player.STATE_BUFFERING
    return PlayerPlaybackSnapshot(
        isLoading = isLoading,
        renderedFrames = videoDecoderCounters?.renderedOutputBufferCount ?: -1,
        renderedAudio = audioDecoderCounters?.renderedOutputBufferCount ?: -1,
        droppedFrames = videoDecoderCounters?.droppedBufferCount ?: -1,
        // Tracks are known once the source is opened and its container read.
        isOpening = isLoading && currentTracks.isEmpty,
        isPlaying = isPlaying,
        isEnded = playbackState == Player.STATE_ENDED,
        durationMs = duration.coerceAtLeast(0L),
        positionMs = currentPosition.coerceAtLeast(0L),
        bufferedPositionMs = bufferedPosition.coerceAtLeast(0L),
        playbackSpeed = playbackParameters.speed,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        isLive = isCurrentMediaItemLive,
        liveWindowOffsetMs = if (isCurrentMediaItemLive && currentTimeline.periodCount == 1) {
            currentTimeline.getWindow(currentMediaItemIndex, androidx.media3.common.Timeline.Window())
                .positionInFirstPeriodMs.takeIf { it >= 0 }
        } else null,
    )
}

private fun ExoPlayer.videoDimensions(): Pair<Int, Int> {
    val format = videoFormat ?: return videoSize.width to videoSize.height
    val hasCrop = format.decodedWidth != Format.NO_VALUE &&
        format.decodedHeight != Format.NO_VALUE &&
        (format.decodedWidth > format.width || format.decodedHeight > format.height)
    val baseWidth = if (hasCrop) format.width else (format.width.takeIf { it > 0 } ?: videoSize.width)
    val baseHeight = if (hasCrop) format.height else (format.height.takeIf { it > 0 } ?: videoSize.height)
    val ratio = format.pixelWidthHeightRatio
    return if (ratio != 1f) (baseWidth * ratio).roundToInt() to baseHeight else baseWidth to baseHeight
}

private fun ExoPlayer.shouldKeepPlayerScreenOn(): Boolean =
    playerError == null &&
        playWhenReady &&
        playbackState in setOf(Player.STATE_BUFFERING, Player.STATE_READY)

private data class TrackSelectionSnapshot(
    val trackType: Int,
    val index: Int,
    val id: String?,
    val language: String?,
    val label: String?,
    val sampleMimeType: String?,
    val codecs: String?,
    val channelCount: Int,
    val roleFlags: Int,
)

private fun ExoPlayer.captureSelectedTrack(trackType: Int): TrackSelectionSnapshot? {
    // A track that was just requested isn't selected in currentTracks yet.
    val requested = currentTracks.groups.firstOrNull {
        it.type == trackType && it.mediaTrackGroup in trackSelectionParameters.overrides
    }
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != trackType) continue
        if (group == requested || requested == null && group.isSelected) {
            val format = group.mediaTrackGroup.getFormat(0)
            return TrackSelectionSnapshot(
                trackType = trackType,
                index = idx,
                id = format.id,
                language = format.language,
                label = format.label,
                sampleMimeType = format.sampleMimeType,
                codecs = format.codecs,
                channelCount = format.channelCount,
                roleFlags = format.roleFlags,
            )
        }
        idx++
    }
    return null
}

private fun ExoPlayer.restoreTrackSelection(selection: TrackSelectionSnapshot): Boolean {
    selection.id?.takeIf { it.isNotBlank() }?.let { id ->
        val restored = selectTrackByPredicate(selection.trackType, "id=$id") { _, format ->
            format.id == id
        }
        if (restored) {
            return true
        }
    }

    selection.label?.takeIf { it.isNotBlank() }?.let { label ->
        val restored = selectTrackByPredicate(selection.trackType, "label=$label") { _, format ->
            format.label.equals(label, ignoreCase = true) &&
                (selection.language.isNullOrBlank() ||
                    format.language.equals(selection.language, ignoreCase = true))
        }
        if (restored) {
            return true
        }
    }

    val technicalMatchIndexes = mutableListOf<Int>()
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != selection.trackType) continue
        val format = group.mediaTrackGroup.getFormat(0)
        if (
            !selection.language.isNullOrBlank() &&
            format.language.equals(selection.language, ignoreCase = true) &&
            format.sampleMimeType == selection.sampleMimeType &&
            format.codecs == selection.codecs &&
            format.channelCount == selection.channelCount &&
            format.roleFlags == selection.roleFlags
        ) {
            technicalMatchIndexes.add(idx)
        }
        idx++
    }
    if (technicalMatchIndexes.size == 1) {
        return selectTrackByIndex(selection.trackType, technicalMatchIndexes.first())
    }

    return selectTrackByIndex(selection.trackType, selection.index)
}

private fun PlaybackException.isDecoderFailure(): Boolean =
    errorCode in setOf(
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
    )

private fun PlayerResizeMode.toExoResizeMode(): Int =
    when (this) {
        PlayerResizeMode.Fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        PlayerResizeMode.Fill -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        PlayerResizeMode.Zoom -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    }

private fun PlayerView.syncLibassOverlay(
    player: ExoPlayer,
    enabled: Boolean,
    renderMode: String = "VIDEO_EFFECT",
    tunnelingEnabled: Boolean = false,
) {
    // Atlas pipeline always draws through AssSubtitleSurfaceView in the top-level overlay container.
    val containerId = R.id.libass_overlay_container_gl
    val overlayContainer = findViewById<android.widget.FrameLayout>(containerId) ?: return
    // Overlay is needed only in OVERLAY render mode or tunneled playback.
    // VIDEO_EFFECT draws subtitles directly onto each video frame - no overlay needed.
    val needsOverlay = enabled && (renderMode == "OVERLAY" || tunnelingEnabled)
    val boundPlayer = getTag(R.id.libass_overlay_bound_player) as? ExoPlayer
    val hasOverlayChild = overlayContainer.hasAssOverlayChild()

    if (!needsOverlay) {
        if (hasOverlayChild) {
            overlayContainer.removeAssOverlayChildren()
        }
        if (boundPlayer != null) {
            boundPlayer.getAssHandlerCompat()?.videoFrameCallback = null
            setTag(R.id.libass_overlay_bound_player, null)
        }
        return
    }

    val assHandler = player.getAssHandlerCompat() ?: return
    if (boundPlayer === player && hasOverlayChild) {
        return
    }

    overlayContainer.removeAssOverlayChildren()
    val assSubtitleView = AssSubtitleSurfaceView(overlayContainer.context, assHandler)
    // Wire video frame callback to drive subtitle rendering.
    // The primary path (VideoFrameMetadataListener) provides vsync-pinned timing.
    // When it doesn't fire (tunneled playback), AssPositionRenderer in the
    // RenderersFactory provides position-based fallback on every render loop.
    assHandler.videoFrameCallback = { presentationTimeUs, releaseTimeNs ->
        assSubtitleView.requestRender(presentationTimeUs, releaseTimeNs)
    }
    overlayContainer.addView(
        assSubtitleView,
        android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
    )
    setTag(R.id.libass_overlay_bound_player, player)
    post { syncLibassOverlayGeometry() }
}
private fun android.widget.FrameLayout.hasAssOverlayChild(): Boolean {
    for (index in 0 until childCount) {
        if (getChildAt(index) is AssSubtitleSurfaceView) {
            return true
        }
    }
    return false
}

private fun android.widget.FrameLayout.removeAssOverlayChildren() {
    for (index in childCount - 1 downTo 0) {
        if (getChildAt(index) is AssSubtitleSurfaceView) {
            removeViewAt(index)
        }
    }
}

private fun PlayerView.releaseLibassOverlay() {
    findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
        ?.removeAssOverlayChildren()
    setTag(R.id.libass_overlay_bound_player, null)
}

private const val PIP_FALLBACK_SUBTITLE_SCALE = 0.4f

/** Height of a fitted video inside [viewSize], or null if either size is unknown. */
private fun displayedVideoHeightPx(viewSize: IntSize, videoSize: VideoSize): Float? {
    if (viewSize.width <= 0 || viewSize.height <= 0 || videoSize.width <= 0 || videoSize.height <= 0) return null
    val videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
    return minOf(viewSize.height.toFloat(), viewSize.width / videoAspect)
}

/**
 * Remembers the last subtitle style applied to a [PlayerView] so the style is not set again on
 * every snapshot.
 */
private class SubtitleStyleGuard {
    private var view: PlayerView? = null
    private var style: SubtitleStyleState? = null
    private var pipVideoHeightPx: Float? = null

    fun shouldApply(view: PlayerView, style: SubtitleStyleState, pipVideoHeightPx: Float?): Boolean {
        if (this.view === view && this.style == style && this.pipVideoHeightPx == pipVideoHeightPx) {
            return false
        }
        this.view = view
        this.style = style
        this.pipVideoHeightPx = pipVideoHeightPx
        return true
    }
}

/**
 * [pipVideoHeightPx] is null outside PiP. In PiP it is the video height outside PiP (0 if unknown),
 * so subtitles shrink and grow with the video exactly as it is shown full screen.
 */

private fun transformedChildBoundsInParent(child: View): android.graphics.RectF? {
    if (child.width <= 0 || child.height <= 0) return null
    return android.graphics.RectF(0f, 0f, child.width.toFloat(), child.height.toFloat()).also { bounds ->
        child.matrix.mapRect(bounds)
        bounds.offset(child.left.toFloat(), child.top.toFloat())
    }
}

private data class LibassOverlayMargins(
    val top: Int,
    val bottom: Int,
    val left: Int,
    val right: Int
)

private fun libassOverlayMargins(
    overlayWidth: Int,
    overlayHeight: Int,
    videoBounds: android.graphics.RectF
): LibassOverlayMargins? {
    if (
        overlayWidth <= 0 || overlayHeight <= 0 ||
        !videoBounds.left.isFinite() || !videoBounds.top.isFinite() ||
        !videoBounds.right.isFinite() || !videoBounds.bottom.isFinite() ||
        videoBounds.width() <= 0f || videoBounds.height() <= 0f
    ) {
        return null
    }
    return LibassOverlayMargins(
        top = videoBounds.top.roundToInt(),
        bottom = (overlayHeight - videoBounds.bottom).roundToInt(),
        left = videoBounds.left.roundToInt(),
        right = (overlayWidth - videoBounds.right).roundToInt()
    )
}

/**
 * Computes the distance from the libass overlay frame to the visible video rectangle
 * using the actual transformed bounds of exo_content_frame, then applies them to
 * AssHandler. Only runs when the overlay SurfaceView exists (OVERLAY render mode).
 */
private fun PlayerView.syncLibassOverlayGeometry() {
    val overlay = findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
    val assOverlayView = overlay?.findAssOverlayChild()
    val contentFrame = findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
    val exoPlayer = player as? ExoPlayer
    val assHandler = exoPlayer?.getAssHandlerCompat()

    if (assOverlayView == null || assHandler == null || contentFrame == null) return

    val overlayWidth = overlay?.width ?: 0
    val overlayHeight = overlay?.height ?: 0
    val videoBounds = transformedChildBoundsInParent(contentFrame) ?: return
    val margins = libassOverlayMargins(overlayWidth, overlayHeight, videoBounds) ?: return

    assHandler.setMargins(margins.top, margins.bottom, margins.left, margins.right)
    assHandler.setUseMargins(false)
    assOverlayView.invalidateSubtitles()
}

private fun android.widget.FrameLayout.findAssOverlayChild(): AssSubtitleSurfaceView? {
    for (index in 0 until childCount) {
        val child = getChildAt(index)
        if (child is AssSubtitleSurfaceView) {
            return child
        }
    }
    return null
}

/**
 * [pipVideoHeightPx] is null outside PiP. In PiP it is the video height outside PiP (0 if unknown),
 * so subtitles shrink and grow with the video exactly as it is shown full screen.
 */
private fun PlayerView.applySubtitleStyle(style: SubtitleStyleState, pipVideoHeightPx: Float? = null) {
    (player as? ExoPlayer)?.getAssHandlerCompat()?.applyAssFontScaleCompat(style.assScale.toFloat())
    findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
        ?.findAssOverlayChild()
        ?.invalidateSubtitles()
    subtitleView?.apply {
        val baseBottomPaddingFraction = SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION * 2f / 3f
        val offsetFraction = (style.bottomOffset / 1000f).coerceIn(0f, 0.2f)
        val bottomPaddingFraction = (baseBottomPaddingFraction + offsetFraction).coerceIn(0f, 0.4f)

        setApplyEmbeddedStyles(false)
        setApplyEmbeddedFontSizes(false)
        setBottomPaddingFraction(bottomPaddingFraction)
        setStyle(
            CaptionStyleCompat(
                style.textColor.toArgb(),
                style.backgroundColor.toArgb(),
                android.graphics.Color.TRANSPARENT,
                if (style.outlineEnabled) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE,
                style.outlineColor.toArgb(),
                if (style.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT,
            )
        )
        val fontSizeSp = style.fontSizeSp.toFloat()
        when {
            pipVideoHeightPx == null -> setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
            // The PiP window matches the video, so a fraction of its height follows window resizes.
            pipVideoHeightPx > 0f -> setFractionalTextSize(
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSizeSp, resources.displayMetrics) /
                    pipVideoHeightPx,
            )
            // Full-screen size unknown: fall back to a fixed PiP scale.
            else -> setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp * PIP_FALLBACK_SUBTITLE_SCALE)
        }
    }
}

/**
 * A downloaded file is read from disk, so it needs a much smaller buffer than a stream.
 * `content:` URIs that do not come from a download provider point at local files too.
 */
private fun MediaItem.isLocalFileSource(): Boolean {
    val uri = localConfiguration?.uri ?: return false
    return when (uri.scheme?.lowercase()) {
        "file" -> true
        "content" -> !uri.authority.orEmpty().contains("downloads", ignoreCase = true)
        else -> false
    }
}

/**
 * Cheap fingerprint of the player's audio groups and their selection. The full track list is
 * only rebuilt when this signature changes, so the runtime tick does not allocate a new list.
 */
private fun ExoPlayer.audioTrackSignature(): String {
    val signature = StringBuilder()
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        signature.append(group.length).append(':')
            .append(group.isSelected).append(':')
        val trackCount = group.mediaTrackGroup.length
        if (trackCount > 0) {
            val format = group.mediaTrackGroup.getFormat(0)
            signature.append(format.id).append(':').append(format.language)
        }
        signature.append(';')
    }
    return signature.toString()
}

/** Caches the audio track list and rebuilds it only when the track signature changes. */
private class AudioTrackCache {
    private var signature: String? = null
    private var tracks: List<AudioTrack> = emptyList()

    fun tracks(player: ExoPlayer, context: Context): List<AudioTrack> {
        val currentSignature = player.audioTrackSignature()
        if (currentSignature != signature) {
            signature = currentSignature
            tracks = player.extractAudioTracks(context)
        }
        return tracks
    }
}

private fun ExoPlayer.extractAudioTracks(context: Context): List<AudioTrack> {
    val tracks = mutableListOf<AudioTrack>()
    val trackNameProvider = CustomDefaultTrackNameProvider(context.resources)
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        val format = group.mediaTrackGroup.getFormat(0)
        val label = trackNameProvider.getTrackName(format).takeIf { it.isNotBlank() }
            ?: runBlocking { getString(Res.string.compose_player_track_number, idx + 1) }
        tracks.add(
            AudioTrack(
                index = idx,
                id = format.id ?: idx.toString(),
                label = label,
                language = format.language,
                isSelected = group.isSelected,
            )
        )
        idx++
    }
    return tracks
}

private fun ExoPlayer.applySubtitleTrackPreferences(
    preferredLanguage: String,
    useForcedSubtitles: Boolean,
    autoSelectionApplied: Boolean,
    hasActiveSubtitle: Boolean,
    useCustomSubtitles: Boolean,
) {
    if ((hasActiveSubtitle || useCustomSubtitles) && autoSelectionApplied) {
        return
    }

    val builder = trackSelectionParameters.buildUpon()
    val resolvedPreferred = exoPreferredTextLanguage(preferredLanguage)

    if (resolvedPreferred == null) {
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        builder.setPreferredTextLanguage(null)
    } else {
        val userDisabledSubtitles = autoSelectionApplied && !hasActiveSubtitle
        val shouldSuppressExoAutoSelect = useForcedSubtitles && !autoSelectionApplied
        if (!userDisabledSubtitles && !shouldSuppressExoAutoSelect) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        }
        if (!shouldSuppressExoAutoSelect) {
            builder.setPreferredTextLanguage(resolvedPreferred)
        }
    }

    val currentFlags = trackSelectionParameters.ignoredTextSelectionFlags
    val newFlags = if (!useForcedSubtitles) {
        currentFlags or C.SELECTION_FLAG_FORCED
    } else {
        currentFlags and C.SELECTION_FLAG_FORCED.inv()
    }
    builder.setIgnoredTextSelectionFlags(newFlags)
    trackSelectionParameters = builder.build()
}

private fun exoPreferredTextLanguage(preferredLanguage: String): String? {
    val normalized = normalizeLanguageCode(preferredLanguage) ?: return null
    return when (normalized) {
        SubtitleLanguageOption.NONE,
        SubtitleLanguageOption.FORCED,
        -> null
        SubtitleLanguageOption.DEVICE ->
            DeviceLanguagePreferences.preferredLanguageCodes().firstOrNull()
        else -> normalized
    }
}

private fun ExoPlayer.extractSubtitleTracks(context: Context): List<SubtitleTrack> {
    val tracks = mutableListOf<SubtitleTrack>()
    val trackNameProvider = CustomDefaultTrackNameProvider(context.resources)
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_TEXT) continue
        val format = group.mediaTrackGroup.getFormat(0)
        val hasForcedSelectionFlag = (format.selectionFlags and C.SELECTION_FLAG_FORCED) != 0
        tracks.add(
            SubtitleTrack(
                index = idx,
                id = format.id ?: idx.toString(),
                label = trackNameProvider.getSubtitleTrackName(format),
                language = format.language,
                isSelected = group.isSelected,
                isForced = inferForcedSubtitleTrack(
                    label = format.label,
                    language = format.language,
                    trackId = format.id,
                    hasForcedSelectionFlag = hasForcedSelectionFlag,
                ),
                formatBadge = format.subtitleFormatBadge(),
            )
        )
        idx++
    }
    return tracks
}

private fun Format.subtitleFormatBadge(): SubtitleFormatBadge? {
    if (isAssSubtitleFormat()) return SubtitleFormatBadge.ASS
    val mimeTypes = listOfNotNull(sampleMimeType) +
        codecs?.split(',')?.map { it.trim().lowercase() }.orEmpty()
    return when {
        MimeTypes.APPLICATION_PGS in mimeTypes -> SubtitleFormatBadge.PGS
        MimeTypes.APPLICATION_VOBSUB in mimeTypes -> SubtitleFormatBadge.VOBSUB
        MimeTypes.APPLICATION_DVBSUBS in mimeTypes -> SubtitleFormatBadge.DVB
        else -> null
    }
}

private fun ExoPlayer.selectTrackByIndex(trackType: Int, targetIndex: Int): Boolean {
    return selectTrackByPredicate(trackType, "index=$targetIndex") { idx, _ ->
        idx == targetIndex
    }
}

private fun ExoPlayer.selectTrackByPredicate(
    trackType: Int,
    targetDescription: String,
    predicate: (index: Int, format: Format) -> Boolean,
): Boolean {
    val typeName = if (trackType == C.TRACK_TYPE_AUDIO) "AUDIO" else "TEXT"
    Log.d(TAG, "selectTrack: type=$typeName target=$targetDescription")
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != trackType) continue
        val format = group.mediaTrackGroup.getFormat(0)
        if (!predicate(idx, format)) {
            idx++
            continue
        }
        Log.d(TAG, "selectTrack: found group at idx=$idx, format.id=${format.id}, lang=${format.language}, label=${format.label}")
        trackSelectionParameters = trackSelectionParameters
            .buildUpon()
            .setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, listOf(0))
            )
            .build()
        Log.d(TAG, "selectTrack: override applied")
        return true
    }
    Log.w(TAG, "selectTrack: no group found for type=$typeName target=$targetDescription (total groups scanned=$idx)")
    return false
}

private fun ExoPlayer.logCurrentTracks(context: String) {
    Log.d(TAG, "--- logCurrentTracks ($context) ---")
    Log.d(TAG, "  textDisabled=${trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
    for (group in currentTracks.groups) {
        val typeName = when (group.type) {
            C.TRACK_TYPE_AUDIO -> "AUDIO"
            C.TRACK_TYPE_TEXT -> "TEXT"
            C.TRACK_TYPE_VIDEO -> "VIDEO"
            else -> "OTHER(${group.type})"
        }
        if (group.type != C.TRACK_TYPE_TEXT && group.type != C.TRACK_TYPE_AUDIO) continue
        val format = group.mediaTrackGroup.getFormat(0)
        Log.d(TAG, "  group type=$typeName id=${format.id} lang=${format.language} label=${format.label} selected=${group.isSelected} supported=${group.isSupported}")
    }
    Log.d(TAG, "--- end logCurrentTracks ---")
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun PlayerView.videoBoundsFraction(aspectRatio: Float): RectF? {
    val subtitleView = this.subtitleView ?: return null
    val viewWidth = subtitleView.width.toFloat()
    val viewHeight = subtitleView.height.toFloat()
    if (viewWidth <= 0f || viewHeight <= 0f) return null

    if (aspectRatio > 0f) {
        val parentRatio = viewWidth / viewHeight
        return if (parentRatio > aspectRatio) {
            val fitW = viewHeight * aspectRatio
            val leftPx = (viewWidth - fitW) / 2f
            RectF(leftPx / viewWidth, 0f, (leftPx + fitW) / viewWidth, 1f)
        } else {
            val fitH = viewWidth / aspectRatio
            val topPx = (viewHeight - fitH) / 2f
            RectF(0f, topPx / viewHeight, 1f, (topPx + fitH) / viewHeight)
        }
    }

    val contentFrame = getTag(androidx.media3.ui.R.id.exo_content_frame) as? AspectRatioFrameLayout
        ?: findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
            ?.also { setTag(androidx.media3.ui.R.id.exo_content_frame, it) }
        ?: return null
    val frameWidth = contentFrame.width.toFloat()
    val frameHeight = contentFrame.height.toFloat()
    if (frameWidth <= 0f || frameHeight <= 0f) return null
    if (frameWidth > viewWidth || frameHeight > viewHeight) return null
    val left = contentFrame.x / viewWidth
    val top = contentFrame.y / viewHeight
    return RectF(
        left,
        top,
        left + frameWidth / viewWidth,
        top + frameHeight / viewHeight,
    )
}

/**
 * Layout the app's FFmpeg audio decoder mixes surround audio down to. [normalize] lowers the mix
 * so it cannot clip, at the cost of overall volume.
 */
private data class FfmpegAudioDownmix(
    val channels: AudioOutputChannels,
    val normalize: Boolean,
)

@androidx.annotation.OptIn(UnstableApi::class)
private class SubtitleOffsetRenderersFactory(
    context: Context,
    private val subtitleDelayUsProvider: () -> Long,
    private val audioDelayUsProvider: () -> Long,
    private val audioAmplificationDbProvider: () -> Int,
    private val nightModeProvider: () -> NightMode,
    private val audioDownmix: FfmpegAudioDownmix?,
    private val preferAppAudioDecoder: Boolean,
    private val centerMixLevelDbProvider: () -> Int,
    private val onFfmpegAudioRenderer: (FfmpegAudioRenderer?) -> Unit,
    private val shouldNormalizeCuePositionProvider: () -> Boolean,
    private val shouldStripSdhProvider: () -> Boolean,
    private val presentCues: (List<Cue>) -> List<Cue>,
    private val videoBoundsFractionProvider: () -> RectF?,
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val baseAudioSink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(
                arrayOf(
                    GainAudioProcessor(audioAmplificationDbProvider),
                    NightModeAudioProcessor(nightModeProvider),
                ),
            )
            .build()
        return AudioSyncTaps.wrapAudioSink(baseAudioSink)
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val startIndex = out.size
        super.buildAudioRenderers(
            context,
            if (preferAppAudioDecoder) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER else extensionRendererMode,
            DolbyFreeMediaCodecSelector(mediaCodecSelector),
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        val ffmpegRenderer = out.subList(startIndex, out.size).filterIsInstance<FfmpegAudioRenderer>().firstOrNull()
        ffmpegRenderer?.run {
            if (audioDownmix != null) {
                setAudioOutputChannels(audioDownmix.channels.ffmpegLayoutName, audioDownmix.channels.channelCount)
                setDownmixNormalizationEnabled(audioDownmix.normalize)
            } else {
                setAudioOutputChannels(null, 0)
                setDownmixNormalizationEnabled(false)
            }
            setCenterMixLevelDb(centerMixLevelDbProvider())
        }
        onFfmpegAudioRenderer(ffmpegRenderer)
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: android.os.Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        val normalizingOutput = CueNormalizingTextOutput(
            delegate = output,
            shouldNormalizeCuePositionProvider = shouldNormalizeCuePositionProvider,
            shouldStripSdhProvider = shouldStripSdhProvider,
            presentCues = presentCues,
            videoBoundsFractionProvider = videoBoundsFractionProvider,
        )
        val startIndex = out.size
        super.buildTextRenderers(context, normalizingOutput, outputLooper, extensionRendererMode, out)
        for (index in startIndex until out.size) {
            out[index] = SubtitleOffsetRenderer(
                baseRenderer = out[index],
                subtitleDelayUsProvider = subtitleDelayUsProvider,
                audioDelayUsProvider = audioDelayUsProvider,
            )
        }
    }
}

/**
 * Hides the crashing platform Dolby decoders (e.g. `c2.dolby.eac3.decoder.eac3`) from the
 * MediaCodec audio renderer so the bundled ffmpeg extension renderer handles AC-3/E-AC-3
 * (including E-AC-3 JOC) from the very first prepare attempt instead of failing once and retrying.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class DolbyFreeMediaCodecSelector(
    private val delegate: MediaCodecSelector,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val decoderInfos = delegate.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder,
        )
        if (mimeType != MimeTypes.AUDIO_AC3 &&
            mimeType != MimeTypes.AUDIO_E_AC3 &&
            mimeType != MimeTypes.AUDIO_E_AC3_JOC
        ) {
            return decoderInfos
        }
        return decoderInfos.filterNot { it.name.contains("dolby", ignoreCase = true) }
    }
}

private class CueNormalizingTextOutput(
    private val delegate: TextOutput,
    private val shouldNormalizeCuePositionProvider: () -> Boolean,
    private val shouldStripSdhProvider: () -> Boolean,
    private val presentCues: (List<Cue>) -> List<Cue>,
    private val videoBoundsFractionProvider: () -> RectF?,
) : TextOutput {
    override fun onCues(cueGroup: CueGroup) {
        val processed = cueGroup.cues.mapNotNull(::processCue)
        delegate.onCues(CueGroup(presentCues(processed), cueGroup.presentationTimeUs))
    }

    @Deprecated("Uses the deprecated Media3 callback for text outputs.")
    override fun onCues(cues: List<Cue>) {
        delegate.onCues(presentCues(cues.mapNotNull(::processCue)))
    }

    private fun processCue(cue: Cue): Cue? {
        var processed = fixRtlCueText(cue)
        if (shouldStripSdhProvider()) {
            val text = processed.text?.toString() ?: return processed
            val filtered = SubtitleSdhFilter.filter(text) ?: return null
            if (filtered != text) {
                processed = processed.buildUpon().setText(filtered).build()
            }
        }
        if (shouldNormalizeCuePositionProvider()) {
            processed = normalizeCuePosition(processed)
        }
        if (processed.bitmap != null) {
            val bounds = videoBoundsFractionProvider()
            if (bounds != null && bounds.width() > 0f && bounds.height() > 0f) {
                val isIdentity = bounds.left == 0f && bounds.top == 0f
                    && bounds.width() == 1f && bounds.height() == 1f
                if (!isIdentity) {
                    processed = remapBitmapCueToVideoBounds(processed, bounds)
                }
            }
        }
        return processed
    }

    private fun remapBitmapCueToVideoBounds(cue: Cue, bounds: RectF): Cue {
        val builder = cue.buildUpon()
        if (cue.position != Cue.DIMEN_UNSET) {
            builder.setPosition(bounds.left + cue.position * bounds.width())
        }
        if (cue.size != Cue.DIMEN_UNSET) {
            builder.setSize(cue.size * bounds.width())
        }
        if (cue.lineType == Cue.LINE_TYPE_FRACTION && cue.line != Cue.DIMEN_UNSET) {
            builder.setLine(bounds.top + cue.line * bounds.height(), Cue.LINE_TYPE_FRACTION)
        }
        if (cue.bitmapHeight != Cue.DIMEN_UNSET) {
            builder.setBitmapHeight(cue.bitmapHeight * bounds.height())
        }
        return builder.build()
    }

    private fun normalizeCuePosition(cue: Cue): Cue {
        if (cue.bitmap != null || cue.verticalType != Cue.TYPE_UNSET || cue.line == Cue.DIMEN_UNSET) {
            return cue
        }
        return cue.buildUpon()
            .setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET)
            .setLineAnchor(Cue.TYPE_UNSET)
            .build()
    }

    private fun fixRtlCueText(cue: Cue): Cue {
        val text = cue.text ?: return cue
        if (!containsRtlChars(text)) return cue
        val original = text.toString()
        val fixed = original.split('\n').joinToString("\n") { line ->
            moveLeadingRtlPunctuationToEnd(line)
        }
        if (fixed == original) return cue
        return cue.buildUpon().setText(SpannableString(fixed)).build()
    }

    private fun moveLeadingRtlPunctuationToEnd(line: String): String {
        if (line.isEmpty()) return line
        var end = 0
        while (end < line.length && line[end] in RTL_PUNCTUATION) end++
        if (end == 0) return line
        return line.substring(end) + line.substring(0, end)
    }

    private fun containsRtlChars(text: CharSequence): Boolean {
        for (char in text) {
            val directionality = Character.getDirectionality(char)
            if (
                directionality == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
                directionality == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
            ) {
                return true
            }
        }
        return false
    }

    companion object {
        private val RTL_PUNCTUATION = setOf('.', ',', '?', '!', '-', ':', ';', '…', ')', '(')
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private class SubtitleOffsetRenderer(
    baseRenderer: Renderer,
    private val subtitleDelayUsProvider: () -> Long,
    private val audioDelayUsProvider: () -> Long,
) : ForwardingRenderer(baseRenderer) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        // The audio delay moves video ahead of the audio clock; subtitles follow the video.
        val adjustedPositionUs = (positionUs + audioDelayUsProvider() - subtitleDelayUsProvider()).coerceAtLeast(0L)
        super.render(adjustedPositionUs, elapsedRealtimeUs)
    }
}

private fun diagnosticElapsedSince(startedAtMs: Long): Long =
    if (startedAtMs <= 0L) -1L else (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L)

private fun diagnosticPlaybackSource(value: String): String = runCatching {
    val uri = Uri.parse(value)
    val host = uri.host.orEmpty()
    val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
    "scheme=${uri.scheme ?: "none"},loopback=$isLoopback"
}.getOrDefault("unparseable")

internal fun isLanPlaybackSource(value: String): Boolean {
    val host = Uri.parse(value).host?.lowercase()?.removeSurrounding("[", "]") ?: return false
    if (host == "localhost" || host == "::1" || host.endsWith(".local")) return true
    if (':' in host) return host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80:")
    val parts = host.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return false }
    return parts.size == 4 && (parts[0] == 127 || parts[0] == 10 ||
        parts[0] == 192 && parts[1] == 168 || parts[0] == 172 && parts[1] in 16..31 ||
        parts[0] == 169 && parts[1] == 254)
}

private fun isLoopbackPlaybackSource(value: String): Boolean = runCatching {
    when (Uri.parse(value).host.orEmpty().lowercase()) {
        "127.0.0.1", "localhost", "::1" -> true
        else -> false
    }
}.getOrDefault(false)

private fun diagnosticPlayerMessage(value: String?): String =
    value?.replace('\n', ' ')?.replace('\r', ' ')?.take(160) ?: "none"

private fun diagnosticThrowableChain(value: Throwable): String =
    generateSequence(value) { it.cause }
        .take(6)
        .joinToString(" -> ") { error -> error.javaClass.simpleName }

internal class SubtitleRequestHeaderDataSourceFactory(
    private val upstreamFactory: DataSource.Factory,
    private val externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        SubtitleRequestHeaderDataSource(
            upstream = upstreamFactory.createDataSource(),
            externalSubtitles = externalSubtitles,
        )
}

internal class SubtitleRequestHeaderDataSource(
    private val upstream: DataSource,
    private val externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val url = dataSpec.uri.toString()
        val subtitle = externalSubtitles.find { it.url == url }
        val headers = subtitle?.headers
        
        return if (headers.isNullOrEmpty()) {
            upstream.open(dataSpec)
        } else {
            val mergedHeaders = dataSpec.httpRequestHeaders.toMutableMap()
            headers.forEach { (key, value) ->
                mergedHeaders[key] = value
            }
            upstream.open(dataSpec.buildUpon().setHttpRequestHeaders(mergedHeaders).build())
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        upstream.close()
    }
}

private fun exoVideoCodec(video: Format?): String? {
    if (video == null) return null
    val mime = video.sampleMimeType
    // For Dolby Vision the mime is always video/dolby-vision regardless of the base codec.
    // Resolve the actual base codec from the codecs string prefix.
    if (mime == MimeTypes.VIDEO_DOLBY_VISION) {
        val c = video.codecs.orEmpty().lowercase()
        return when {
            c.startsWith("dvhe") || c.startsWith("dvh1") -> "HEVC"
            c.startsWith("dvav") || c.startsWith("dva1") -> "AVC"
            c.startsWith("dav1") -> "AV1"
            else -> "HEVC" // safe default for unknown DV profiles
        }
    }
    return CustomDefaultTrackNameProvider.resolveCodecName(mime, video.codecs)
}

private fun Format.hdrFormats(): List<String> = buildList {
    val lowerCodecs = codecs.orEmpty().lowercase()
    if (sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
        || lowerCodecs.contains("dvhe") || lowerCodecs.contains("dvh1")
        || lowerCodecs.contains("dvav")
        || lowerCodecs.contains("dav1") || lowerCodecs.contains("dva1")
    ) {
        add("DV")
    }
    when (colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> add("HDR10")
        C.COLOR_TRANSFER_HLG -> add("HLG")
    }
}

private val DTS_HD_MA_LABEL = Regex("""\b(ma|master audio)\b""")

private fun exoAudioProfiles(audio: Format?): List<String> {
    if (audio == null) return emptyList()
    val mime = audio.sampleMimeType.orEmpty().lowercase()
    val codecs = audio.codecs.orEmpty().lowercase()
    val label = audio.label.orEmpty().lowercase()
    val combined = "$codecs $label"
    return buildList {
        if (combined.contains("atmos")) add("Atmos")
        if (combined.contains("dts:x") || combined.contains("dtsx")
            || mime == MimeTypes.AUDIO_DTS_X) add("DTS:X")
        val isDtsHd = combined.contains("dts-hd") || combined.contains("dtshd")
            || codecs.startsWith("dtsh") || codecs.startsWith("dtsl")
        if (codecs.startsWith("dtsl") || (isDtsHd && DTS_HD_MA_LABEL.containsMatchIn(combined))) add("DTS-HD MA")
        else if (isDtsHd) add("DTS-HD")
    }
}

private fun Format.exoBitDepth(): Int? {
    colorInfo?.lumaBitdepth?.takeIf { it > 0 }?.let { return it }
    val c = codecs.orEmpty().lowercase()
    return when {
        c.startsWith("hev1.2.") || c.startsWith("hvc1.2.") -> 10
        c.contains("dvhe") || c.contains("dvh1") -> 10 // DV profile 5/7/8: 10-bit HEVC
        c.startsWith("dav1") -> 10 // DV profile 10: 10-bit AV1
        // dvav/dva1 (DV profile 9) is 8-bit AVC — no fallback needed
        else -> null
    }
}
