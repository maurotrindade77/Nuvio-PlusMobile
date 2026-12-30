@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.os.Bundle
import com.nuvio.app.features.p2p.*
import androidx.media3.common.C
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.request.SuccessResult
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.home.components.continueWatchingRequest
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.nuvio.app.features.addons.fetchPlaybackAddonStreamsResponse
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamList
import com.nuvio.app.features.streams.StreamSubtitle
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.profiles.ProfileRepository
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Private CI entry point. Disabled in the separate trial, absent in the original edition. */
class PlaybackFixtureActivity : ComponentActivity() {
    private var controller: PlayerEngineController? = null
    private var snapshot = PlayerPlaybackSnapshot()
    private var failed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (packageName != "com.nuvio.plus.performance" && !android.os.Build.MODEL.contains("sdk", ignoreCase = true) &&
            !android.os.Build.HARDWARE.startsWith("ranchu")
        ) return finish()
        val scenario = intent.getStringExtra("scenario")
        val mode = when (scenario) {
            "roundHls", "roundDash", "roundLive", "roundProgressive", "roundIncident", "roundLate",
            "mpvNone", "mpvOff", "mpvSrt", "mpvAss", "mpvNoneLong", "mpvOffLong", "mpvSrtLong", "mpvAssLong",
            "offlineQueue", "offlineSaved", "captionPaused", "captionImmediate",
            "file-avc", "file-hevc", "file-main10", "file-eac3",
            "range-avc", "range-hevc", "range-main10", "range-eac3",
            "manifestBrief", "manifestTwice", "manifestDash", "manifestDown",
            "avcLocal", "screenDirectLocal", "tierForcedLocal", "screenLocal", "screenRemote", "screenRedirect", "screenTorrent", "tierLocal", "tierRemote", "tierSaved", "tierRedirect", "tierTorrent", "tierEac3", "screenManual", "screenFixed", "native", "rtsp", "formats", "chain", "routes", "filters", "live", "history", "coil", "always", "late", "revoke" -> PlaybackHttpMode.AlwaysAllow
            "block" -> PlaybackHttpMode.Block
            "accept", "cancel" -> PlaybackHttpMode.Ask
            else -> return finish()
        }
        if (scenario == "screenManual" || scenario == "screenFixed") {
            PlayerSettingsRepository.setAutoSwitchPlaybackEngineOnError(scenario == "screenFixed")
        }
        val root = "https://localhost:18443"
        val expectBlock = scenario == "block" || scenario == "cancel"
        val path = when (scenario) {
            "chain" -> "chain"
            "late" -> "secure"
            else -> "initial"
        }
        setContent {
            if (scenario == "offlineQueue") {
                LaunchedEffect(Unit) { exerciseRedirectQueue() }
                return@setContent
            }
            if (scenario == "offlineSaved") {
                SavedDownloadFixture()
                return@setContent
            }
            if (scenario.startsWith("mpv")) {
                ImmediateFixture(scenario)
                return@setContent
            }
            if (scenario.startsWith("round")) {
                TransferFixture(scenario)
                return@setContent
            }
            if (scenario == "captionPaused" || scenario == "captionImmediate") {
                CaptionFixture(scenario == "captionPaused")
                return@setContent
            }
            if (scenario.startsWith("manifest")) {
                if (PlaybackHttpPolicy.state.value.mode != PlaybackHttpMode.AlwaysAllow) {
                    LaunchedEffect(Unit) { report("FAIL expected Always allow before live tests") }
                    return@setContent
                }
                ManifestFixture(root, scenario)
                return@setContent
            }
            if (scenario.startsWith("file-") || scenario.startsWith("range-")) {
                CodecFixture(scenario)
                return@setContent
            }
            if (scenario in listOf("avcLocal", "screenDirectLocal", "tierForcedLocal", "screenLocal", "screenRemote", "screenRedirect", "screenTorrent", "tierLocal", "tierRemote", "tierSaved", "tierRedirect", "tierTorrent", "tierEac3")) {
                if (scenario == "screenLocal" && intent.getBooleanExtra("offlineTransfer", false)) {
                    LaunchedEffect(Unit) { exerciseOfflineTransfer() }
                }
                Main10Fixture(requireNotNull(scenario))
                return@setContent
            }
            if (scenario == "screenFixed" || scenario == "screenManual") {
                ScreenFixture(scenario == "screenManual")
                return@setContent
            }
            if (scenario == "native") {
                NativeFixture()
                return@setContent
            }
            if (scenario == "rtsp") {
                NuvioTheme {
                    PlatformPlayerSurface(
                        sourceUrl = "rtsp://fixture:placeholder@127.0.0.1:18554/fixture",
                        modifier = Modifier.fillMaxSize(), playbackEngine = AndroidPlaybackEngine.ExoPlayer,
                        onControllerReady = { controller = it }, onSnapshot = { snapshot = it },
                        onError = { if (it != null) failed = true },
                    )
                }
                LaunchedEffect(Unit) {
                    repeat(120) {
                        delay(250)
                        if (failed) return@LaunchedEffect report("FAIL RTSP opening")
                        val events = PlaybackAttemptTrace.recent().firstOrNull()?.samples.orEmpty().map { it.event }
                        if (snapshot.isPlaying && snapshot.positionMs >= 1500L && PlaybackTraceEvent.FIRST_FRAME in events &&
                            PlaybackTraceEvent.AUDIO_ADVANCES in events && controller?.getAudioTracks()?.any { it.isSelected } == true
                        ) return@LaunchedEffect report("PASS authenticated RTSP/TCP video audio position=${snapshot.positionMs}")
                    }
                    report("FAIL RTSP timeout")
                }
                return@setContent
            }
            if (scenario == "formats") {
                FormatFixture(root)
                return@setContent
            }
            if (scenario == "filters") {
                NuvioTheme { FiltersFixture(root) }
                return@setContent
            }
            if (scenario == "live" || scenario == "history") {
                LiveFixture(scenario == "history", root)
                return@setContent
            }
            var prepared by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                if (scenario == "routes") {
                    val data = PlatformPlaybackDataSourceFactory.create(
                        this@PlaybackFixtureActivity, emptyMap(), emptyMap(), false,
                    )
                    val factory = DefaultMediaSourceFactory(data)
                    val types = factory.supportedTypes.toSet()
                    val expected = setOf(C.CONTENT_TYPE_HLS, C.CONTENT_TYPE_DASH, C.CONTENT_TYPE_SS,
                        C.CONTENT_TYPE_RTSP, C.CONTENT_TYPE_OTHER)
                    val rtsp = playbackMediaItemFromUrl("rtsp://fixture:placeholder@localhost/test")
                    val sources = listOf("$root/a.m3u8", "$root/a.mpd", "$root/a.ism/Manifest", "$root/a.mp4")
                    val valid = runCatching {
                        sources.forEach { factory.createMediaSource(playbackMediaItemFromUrl(it)) }
                        factory.createMediaSource(rtsp)
                        rtsp.localConfiguration?.uri?.userInfo != null && types.containsAll(expected)
                    }.getOrDefault(false)
                    return@LaunchedEffect report(if (valid) "PASS Media3 factories types=$types" else "FAIL routes types=$types")
                }
                if (scenario == "coil") {
                    val loader = SingletonImageLoader.get(this@PlaybackFixtureActivity)
                    fun request(width: Int = 180, fit: Boolean = false) = continueWatchingRequest(
                        this@PlaybackFixtureActivity, "$root/missing.png", "$root/artwork.png", width, 100, fit,
                    )
                    val prefetch = loader.execute(request()) as? SuccessResult
                    val card = loader.execute(request()) as? SuccessResult
                    val resized = request(360)
                    val transformed = request(fit = true)
                    val reused = prefetch != null && card?.dataSource == DataSource.MEMORY_CACHE &&
                        prefetch.memoryCacheKey == card.memoryCacheKey &&
                        resized.memoryCacheKeyExtras != transformed.memoryCacheKeyExtras &&
                        request().memoryCacheKeyExtras != resized.memoryCacheKeyExtras &&
                        request().memoryCacheKeyExtras != transformed.memoryCacheKeyExtras
                    return@LaunchedEffect report(if (reused) "PASS Coil fallback from memory" else "FAIL Coil ${prefetch?.dataSource} ${card?.dataSource}")
                }
                if (scenario == "always") {
                    if (PlaybackHttpPolicy.state.value.mode != mode) return@LaunchedEffect report("FAIL persistence")
                } else if (!PlaybackHttpPolicy.save(mode)) return@LaunchedEffect report("FAIL preferences")
                val streams = runCatching {
                    fetchPlaybackAddonStreamsResponse("$root/stream.json", true, PlaybackHttpPolicy.state.value)
                }
                if (mode == PlaybackHttpMode.AlwaysAllow && streams.getOrNull() != """{"streams":[]}""") {
                    return@LaunchedEffect report("FAIL streams ${streams.exceptionOrNull()?.javaClass?.simpleName}")
                }
                if (mode != PlaybackHttpMode.AlwaysAllow && streams.isSuccess) return@LaunchedEffect report("FAIL streams allowed")
                report("streams checked")
                prepared = true
                var selected = false
                var sought = false
                var revoked = false
                repeat(240) {
                    delay(250)
                    val player = controller
                    val state = snapshot
                    val events = PlaybackAttemptTrace.recent().flatMap { it.samples }.map { it.event }.toSet()
                    if (it % 12 == 0) report("position=${state.positionMs} playing=${state.isPlaying} events=$events")
                    if (failed) return@LaunchedEffect report(if (expectBlock || revoked) "PASS blocked" else "FAIL playback $events")
                    if (expectBlock || player == null || revoked) return@repeat
                    if (!state.isPlaying || PlaybackTraceEvent.FIRST_FRAME !in events) return@repeat
                    if (!selected) {
                        player.setSubtitleUri("$root/captions.srt")
                        selected = true
                        return@repeat
                    }
                    if (!sought && state.positionMs in 1200L..7000L) {
                        report("frame before seek")
                        if (scenario == "revoke") {
                            revoked = PlaybackHttpPolicy.save(PlaybackHttpMode.Block)
                        } else {
                            player.seekTo(9000L)
                            sought = true
                        }
                    } else if (sought && state.positionMs > 10200L && PlaybackTraceEvent.AUDIO_ADVANCES in events &&
                        player.getAudioTracks().any { it.isSelected }) {
                        return@LaunchedEffect report("PASS frame audio seek position=${state.positionMs}")
                    }
                }
                report("FAIL timeout")
            }
            if (prepared) NuvioTheme {
                PlatformPlayerSurface(
                    sourceUrl = "$root/$path.m3u8?private=fixture",
                    streamType = "hls",
                    sourceHeaders = mapOf("Authorization" to "Bearer synthetic", "Cookie" to "fixture=yes",
                        "Referer" to "$root/private", "X-Provider" to "synthetic"),
                    externalSubtitles = if (expectBlock) emptyList() else listOf(
                        StreamSubtitle("$root/captions.srt", "en", "Captions"),
                    ),
                    playbackEngine = AndroidPlaybackEngine.ExoPlayer,
                    modifier = Modifier.fillMaxSize(),
                    onControllerReady = { controller = it },
                    onSnapshot = { snapshot = it },
                    onError = { if (it != null) failed = true },
                )
            }
        }
    }

    @Composable
    private fun fixtureRuntime(url: String): PlayerScreenRuntime {
        val scope = rememberCoroutineScope()
        return remember(url) {
            PlayerScreenRuntime(PlayerScreenArgs(
                profileId = ProfileRepository.activeProfileId, title = "Fixture", sourceUrl = url,
                sourceAudioUrl = null, sourceHeaders = emptyMap(), sourceResponseHeaders = emptyMap(),
                streamType = null, providerName = "Test", streamTitle = "Fixture", streamSubtitle = null,
                initialBingeGroup = null, pauseDescription = null, onBack = {}, onOpenInExternalPlayer = null,
                onOpenExternalUrl = null, modifier = Modifier, logo = null, poster = null, background = null,
                seasonNumber = null, episodeNumber = null, episodeTitle = null, episodeThumbnail = null,
                contentType = "movie", videoId = "fixture-vod", parentMetaId = "fixture-vod",
                parentMetaType = "movie", providerAddonId = "fixture", torrentInfoHash = null, torrentFileIdx = null,
                torrentFilename = null, torrentTrackers = emptyList(), initialPositionMs = 0,
                initialProgressFraction = null, stream = null, sourceAutoSelected = false,
            )).also {
                it.scope = scope
                it.playerSettingsUiState = PlayerSettingsUiState(streamReuseLastLinkEnabled = false)
            }
        }
    }

    @Composable
    private fun CaptionFixture(paused: Boolean) {
        fun asset(name: String) = android.net.Uri.fromFile(java.io.File(filesDir, "downloads/$name")).toString()
        val subtitles = remember {
            listOf(StreamSubtitle(asset("captions.srt"), "en", "Captions"), StreamSubtitle(asset("styled.ass"), "en", "Styled"))
        }
        var cue by remember { mutableStateOf(false) }
        val observe: (StyledSubtitleCues) -> Unit = remember {
            { cues -> cue = cues.blocks.any { it.text.text.contains("First caption") } }
        }
        NuvioTheme {
            CompositionLocalProvider(LocalMpvCueProbe provides observe, LocalSoftwareRecovery provides true) {
                PlatformPlayerSurface(
                    sourceUrl = asset("video.mp4"), externalSubtitles = subtitles, modifier = Modifier.fillMaxSize(),
                    playbackEngine = AndroidPlaybackEngine.Libmpv, playWhenReady = !paused,
                    onControllerReady = {
                        controller = it
                        it.applySubtitleStyle(SubtitleStyleState(fontSizeSp = 28, appearance = SubtitleAppearance("serif", 16, true, 80, 3)))
                    },
                    onSnapshot = { snapshot = it }, onError = { if (it != null) failed = true },
                )
            }
        }
        LaunchedEffect(Unit) {
            var selected = false
            var first = -1L
            repeat(200) {
                delay(100)
                val sample = snapshot
                val current = controller ?: return@repeat
                if (!selected && sample.durationMs > 15000 && sample.videoWidth > 0) {
                    val tracks = current.getSubtitleTracks()
                    if (tracks.size != 2) return@repeat
                    val srt = tracks.firstOrNull { it.label.contains("Captions") } ?: return@repeat
                    current.selectSubtitleTrack(srt.index)
                    if (paused) current.play()
                    selected = true
                }
                if (cue && first < 0) first = sample.positionMs
                if (failed || sample.positionMs >= 5600) {
                    val ok = !failed && selected && first in 1500L..4999L && !cue && (sample.audioPtsMs ?: 0) > 4000
                    return@LaunchedEffect report("${if (ok) "PASS" else "FAIL"} caption paused=$paused first=$first position=${sample.positionMs} cleared=${!cue} audio=${sample.audioPtsMs}")
                }
            }
            report("FAIL caption paused=$paused first=$first position=${snapshot.positionMs} selected=$selected")
        }
    }

    @Composable
    private fun ImmediateFixture(scenario: String) {
        val long = scenario.endsWith("Long")
        val variant = scenario.removeSuffix("Long")
        fun asset(name: String) = android.net.Uri.fromFile(java.io.File(filesDir, "downloads/$name")).toString()
        val tracks = remember {
            if (variant == "mpvNone") emptyList() else listOf(
                StreamSubtitle(asset("captions.srt"), "en", "Captions"), StreamSubtitle(asset("styled.ass"), "en", "Styled")
            )
        }
        var shown by remember { mutableStateOf(false) }
        var cue by remember { mutableStateOf(false) }
        val output: (StyledSubtitleCues) -> Unit = remember {
            { cues ->
                shown = cues.blocks.isNotEmpty()
                cue = cues.blocks.any {
                    it.text.text.contains(if (variant == "mpvAss") "Styled caption at the top" else "First caption")
                }
            }
        }
        NuvioTheme {
            CompositionLocalProvider(LocalMpvCueProbe provides output, LocalSoftwareRecovery provides true) {
                PlatformPlayerSurface(
                    sourceUrl = asset(if (long) "sustained.mp4" else "video.mp4"), externalSubtitles = tracks,
                    modifier = Modifier.fillMaxSize(), playbackEngine = AndroidPlaybackEngine.Libmpv, playWhenReady = true,
                    onControllerReady = {
                        controller = it
                        it.applySubtitleStyle(SubtitleStyleState(fontSizeSp = 28, appearance = SubtitleAppearance("serif", 16, true, 80, 3)))
                    },
                    onSnapshot = { snapshot = it }, onError = { if (it != null) failed = true },
                )
            }
        }
        LaunchedEffect(Unit) {
            val visualTargets = ArrayDeque(listOf(600L, 3100L, 6500L, 18700L))
            var selected = false
            var first = -1L
            var delta = -1L
            var last: PlayerPlaybackSnapshot? = null
            var initial = -1L
            var bad = 0
            var leaked = false
            val began = android.os.SystemClock.elapsedRealtime()
            repeat(if (long) 860 else 190) {
                delay(100)
                val sample = snapshot
                val current = controller ?: return@repeat
                if (!selected && sample.durationMs > 15000 && sample.videoWidth > 0) {
                    val loaded = current.getSubtitleTracks()
                    if (loaded.size != tracks.size) return@repeat
                    val label = if (variant == "mpvSrt") "Captions" else "Styled"
                    if (tracks.isNotEmpty()) current.selectSubtitleTrack(if (variant == "mpvOff") -1
                        else loaded.firstOrNull { it.label.contains(label) }?.index ?: return@repeat)
                    selected = true
                }
                if (long && visualTargets.isNotEmpty() && sample.positionMs >= visualTargets.first()) {
                    report("visual $variant target=${visualTargets.removeFirst()} position=${sample.positionMs} shown=$shown expected=$cue")
                }
                if (cue && first < 0) {
                    first = sample.positionMs
                    delta = sample.audioPtsMs?.let { kotlin.math.abs(first - it) } ?: -1L
                }
                if (selected && sample.positionMs > 1200 && shown && variant in setOf("mpvNone","mpvOff")) leaked = true
                if (sample.isPlaying && initial < 0) initial = sample.positionMs
                val elapsed = android.os.SystemClock.elapsedRealtime() - began
                if (it % 30 == 0 && initial >= 0) {
                    val old = last
                    if (old != null && (sample.positionMs <= old.positionMs ||
                        (sample.audioPtsMs ?: -1L) <= (old.audioPtsMs ?: -1L) ||
                        (sample.estimatedFrame ?: -1) <= (old.estimatedFrame ?: -1))) bad++
                    last = sample
                }
                if (failed || initial >= 0 && sample.positionMs - initial >= (if (long) 60500 else 5700)) {
                    // ASS may be drawn by libass without Compose text. The visual proof
                    // is independent from these startup checks (see subtitle_samples.py).
                    val ok = !failed && selected && !leaked && bad == 0 && (sample.audioPtsMs ?: 0) > 4000 &&
                        (variant != "mpvSrt" || first in 1500..4999 && !cue && delta in 0..500)
                    return@LaunchedEffect report("${if (ok) "PASS" else "FAIL"} $scenario elapsed=$elapsed first=$first delta=$delta audio=${sample.audioPtsMs} position=${sample.positionMs} leaks=$leaked stalls=$bad")
                }
            }
            report("FAIL $scenario timeout position=${snapshot.positionMs}")
        }
    }

    /** Exercise the production switch actions. Only the two format notifications are synthetic. */
    @Composable
    private fun TransferFixture(scenario: String) {
        val late = scenario == "roundLate"
        val incident = late || scenario == "roundIncident"
        val name = when (scenario) {
            "roundDash" -> "single.mpd"
            "roundLive" -> "liveA.m3u8"
            "roundProgressive" -> "continuous.ts"
            "roundLate" -> "avc.mkv"
            "roundIncident" -> "vod.mp4"
            else -> "vod.m3u8"
        }
        val url = "http://10.0.2.2:18080/$name"
        val args = fixtureRuntime(url).args.copy(videoId = scenario, parentMetaId = scenario)
        var screen by remember { mutableStateOf<PlayerScreenRuntime?>(null) }
        CompositionLocalProvider(LocalRuntimeProbe provides { screen = it }) { NuvioTheme { PlayerScreenContent(args) } }
        LaunchedEffect(Unit) {
            var step = 0
            var start: PlayerPlaybackSnapshot? = null
            var previousEngine: AndroidPlaybackEngine? = null
            var returnPoint = 0L
            repeat(if (late) 1800 else 340) {
                delay(if (late && step == 0) 10L else 250L)
                val runtime = screen ?: return@repeat
                val engine = runtime.playerController?.playbackEngine ?: return@repeat
                val sample = runtime.playbackSnapshot
                if (late && step == 0) {
                    if (engine != AndroidPlaybackEngine.ExoPlayer || sample.renderedFrames > 0 || sample.isPlaying)
                        return@LaunchedEffect report("FAIL $scenario first frame already rendered")
                    if (!runtime.maybeFailoverPlaybackEngine(true) || runtime.maybeFailoverPlaybackEngine(true))
                        return@LaunchedEffect report("FAIL $scenario first intervention")
                    report("transfer $scenario step=0 engine=$engine before-frame buffers=${sample.renderedFrames}")
                    previousEngine = engine
                    step++
                    return@repeat
                }
                if (engine == previousEngine || !sample.isPlaying || sample.isLoading || sample.videoWidth <= 0) return@repeat
                val expected = if (step == 1) AndroidPlaybackEngine.Libmpv else AndroidPlaybackEngine.ExoPlayer
                if (engine != expected) return@LaunchedEffect report("FAIL $scenario unexpected=$engine step=$step")
                val before = start
                if (before == null) {
                    if (late && step == 2 && kotlin.math.abs(sample.positionMs - returnPoint) > 2000)
                        return@LaunchedEffect report("FAIL $scenario recovery position=${sample.positionMs} target=$returnPoint")
                    start = sample
                    return@repeat
                }
                // A sliding playlist advances its start while currentPosition stays near
                // the live edge. Still require real advancement of both native counters.
                val progress = sample.progressSince(before)
                val required = when {
                    late && step == 1 -> 247000L
                    late && step == 2 -> 60500L
                    incident && step == 1 -> 21000L
                    else -> 3000L
                }
                if (progress < required) return@repeat
                if ((sample.audioPtsMs ?: sample.renderedAudio.toLong()) <= (before.audioPtsMs ?: before.renderedAudio.toLong()) ||
                    (sample.estimatedFrame ?: sample.renderedFrames) <= (before.estimatedFrame ?: before.renderedFrames)) return@repeat
                if (scenario == "roundLive") {
                    report("window step=$step live=${sample.isLive} from=${before.positionMs} to=${sample.positionMs} " +
                        "offsetBefore=${before.liveWindowOffsetMs} offsetAfter=${sample.liveWindowOffsetMs}")
                }
                report("transfer $scenario step=$step engine=$engine progress=$progress")
                if (step == 2) return@LaunchedEffect report("PASS $scenario transitions=2 audio=true video=true injected=$incident")
                if (incident) {
                    returnPoint = sample.positionMs
                    if (!runtime.maybeFailoverPlaybackEngine(true) || runtime.maybeFailoverPlaybackEngine(true))
                        return@LaunchedEffect report("FAIL $scenario rearm step=$step")
                } else {
                    runtime.switchPlaybackEngine()
                    if (runtime.maybeFailoverPlaybackEngine(true)) return@LaunchedEffect report("FAIL $scenario manual")
                }
                previousEngine = engine
                start = null
                step++
            }
            val end = screen?.playbackSnapshot
            report("FAIL $scenario timeout step=$step position=${end?.positionMs} engine=${screen?.playerController?.playbackEngine} " +
                "playing=${end?.isPlaying} loading=${end?.isLoading} live=${end?.isLive} offset=${end?.liveWindowOffsetMs} " +
                "audio=${end?.renderedAudio} video=${end?.renderedFrames} before=${start?.positionMs}")
        }
    }

    /** No injected decoder error. Observe the actual controller delivered to the production screen. */
    @Composable
    private fun Main10Fixture(scenario: String) {
        var id by remember { mutableStateOf<String?>(null) }
        val tier = scenario.startsWith("tier")
        val torrent = scenario.endsWith("Torrent")
        val movie = if (scenario == "screenDirectLocal") "hevc.mkv" else if (scenario == "avcLocal") "long-avc.mkv" else if (scenario == "tierEac3") "low-eac3.mkv" else if (tier) "low.mkv" else "main10.mkv"
        val key = if (scenario == "tierSaved") "tierRemote" else scenario
        val resume = remember {
            if (scenario == "tierSaved") com.nuvio.app.features.watchprogress.WatchProgressRepository
                .progressForVideo(key, key)?.lastPositionMs ?: -1L else 0L
        }
        val target = when (scenario) {
            "avcLocal", "tierLocal", "tierRemote" -> 0L
            "tierSaved" -> resume
            else -> 247000L
        }
        if (torrent && id == null) {
            LaunchedEffect(Unit) {
                P2pSettingsRepository.setP2pEnabled(true)
                P2pSettingsRepository.setEnableUpload(false)
                P2pSettingsRepository.setCacheSize(P2pCacheSize.MEMORY_ONLY)
                P2pSettingsRepository.setTorrentProfile(P2pTorrentProfile.BALANCED)
                try {
                    val bytes = java.io.File(filesDir, "downloads/episodes.torrent").readBytes()
                    id = P2pStreamingEngine.registerMetainfo(bytes)
                } catch (_: Exception) {
                    report("FAIL screenTorrent metainfo")
                }
            }
            return
        }
        val url = when {
            torrent -> ""
            scenario.endsWith("Local") -> android.net.Uri.fromFile(java.io.File(filesDir, "downloads/$movie")).toString()
            scenario.endsWith("Redirect") -> "https://10.0.2.2:18443/signed?fixture=$movie"
            else -> "http://10.0.2.2:18080/$movie"
        }
        val args = fixtureRuntime(url).args.copy(
            initialPositionMs = target, videoId = key, parentMetaId = key,
            torrentInfoHash = id, torrentFileIdx = if (torrent) 1 else null,
            torrentFilename = if (torrent) movie else null,
        )
        val previous = remember { PlaybackAttemptTrace.recent().map { it.id }.toSet() }
        val began = remember { android.os.SystemClock.elapsedRealtime() }
        var engine by remember { mutableStateOf(AndroidPlaybackEngine.Auto) }
        val observe = remember {
            { actual: AndroidPlaybackEngine, sample: PlayerPlaybackSnapshot ->
                engine = actual
                snapshot = sample
            }
        }
        var runtime by remember { mutableStateOf<PlayerScreenRuntime?>(null) }
        // Exercise the real Media3 init error and the production transfer path even if
        // the emulator gains Main 10 support. Never inject into the natural controls.
        val selector = remember(scenario) {
            if (scenario != "tierForcedLocal") MediaCodecSelector.DEFAULT
            else MediaCodecSelector { mime, secure, tunnel ->
                if (mime == MimeTypes.VIDEO_H265 && !secure && !tunnel) {
                    report("injected $scenario unavailable-hevc")
                    listOf(MediaCodecInfo.newInstance("c2.nuvio.unavailable.hevc", mime, mime, null,
                        false, true, false, true, false))
                } else MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunnel)
            }
        }
        CompositionLocalProvider(LocalVideoCodecs provides selector,
            LocalPlaybackProbe provides observe, LocalRuntimeProbe provides { runtime = it }) {
            NuvioTheme { PlayerScreenContent(args) }
        }
        LaunchedEffect(Unit) {
            val settings = PlayerSettingsRepository.uiState.value
            if (settings.androidPlaybackEngine != AndroidPlaybackEngine.ExoPlayer || !settings.autoSwitchPlaybackEngineOnError)
                return@LaunchedEffect report("FAIL $scenario preferences")
            var route: String? = null
            var seek: Long? = null
            var last: PlayerPlaybackSnapshot? = null
            var lastSample = -4000L
            var stalled = 0
            var missing = 0
            var linked = false
            var reason = "none"
            var first = -1L
            var transition = -1L
            var original = -1L
            var recordedCodec = false
            if (scenario == "tierSaved" && resume !in 245000..258000)
                return@LaunchedEffect report("FAIL tierSaved missing stored progress=$resume")
            var sought = false
            var crossed = false
            var lastBefore = -1L
            val finish = when (scenario) {
                "avcLocal" -> 1399000L
                "tierLocal" -> 1433000L
                "tierRemote" -> 251000L
                "tierSaved", "tierEac3", "screenDirectLocal", "tierForcedLocal" -> target + 62000L
                else -> 547000L
            }
            val full = scenario == "tierLocal" || scenario == "avcLocal"
            repeat(if (full) 7100 else 1750) {
                delay(if (full && snapshot.positionMs >= finish - 2000) 50L else 250L)
                val elapsed = android.os.SystemClock.elapsedRealtime() - began
                val sample = snapshot
                if (torrent) {
                    val state = P2pStreamingEngine.state.value
                    if (state is P2pStreamingState.Streaming) {
                        if (state.selectedFileIndex != 1 || (route != null && route != state.localUrl))
                            return@LaunchedEffect report("FAIL screenTorrent file or route changed")
                        route = state.localUrl
                        if (elapsed - lastSample >= 4000) report("p2p index=1 generation=${state.payloadGeneration} rx=${state.downloadedBytes} tx=${state.uploadedBytes} exclusive=${state.exclusivePayload} verified=${state.verifiedBytes} delivered=${state.deliveredBytes}")
                    } else if (state is P2pStreamingState.Error || route != null) {
                        return@LaunchedEffect report("FAIL screenTorrent engine state")
                    }
                }
                if (engine == AndroidPlaybackEngine.Libmpv && transition < 0) transition = elapsed
                if (scenario == "tierRemote" && !sought && sample.isPlaying && sample.positionMs >= 3500) {
                    runtime?.seekBy(247000L - sample.positionMs)
                    sought = true
                    last = null
                    lastSample = elapsed
                    seek = null
                    return@repeat
                }
                val anchor = if (sought) 247000L else target
                if (full && sample.positionMs >= finish - 4000) {
                    report("terminal t=$elapsed position=${sample.positionMs} duration=${sample.durationMs} audio=${sample.audioPtsMs} video=${sample.estimatedFrame} ended=${sample.isEnded} playing=${sample.isPlaying} renderedAudio=${sample.renderedAudio} renderedFrames=${sample.renderedFrames} buffer=${sample.bufferedPositionMs}")
                }
                if (full && sample.isPlaying) {
                    if (sample.positionMs < 247000) lastBefore = sample.positionMs
                    else if (lastBefore >= 245000 && sample.positionMs < 249000) crossed = true
                }
                // Capture the real checkpoint as soon as playback reaches it. A 3.5 s
                // wait here can run past audio teardown. EOF is checked separately below.
                val atFinish = full && sample.positionMs >= finish
                if (!atFinish && elapsed - lastSample < 3500 &&
                    (seek != null || !sample.isPlaying || sample.positionMs < anchor - 2000)
                ) return@repeat
                lastSample = elapsed
                val attempts = PlaybackAttemptTrace.recent().filter { it.id !in previous }
                val media3 = attempts.filter { it.engine == "Media3" }
                val error = media3.firstNotNullOfOrNull { row -> row.samples.firstOrNull { it.event == PlaybackTraceEvent.ERROR } }
                val hevc = media3.firstNotNullOfOrNull { it.hevc }
                if (!recordedCodec && hevc != null && (hevc.error != null || sample.isPlaying)) {
                    recordedCodec = true
                    report("codec $scenario profile=${hevc.profile} tier=${hevc.tier} level=${hevc.level} " +
                        "component=${hevc.component} hardware=${hevc.hardware} candidates=${hevc.available} " +
                        "compatible=${hevc.compatible} support=${hevc.support} error=${hevc.error} " +
                        "platform=${hevc.platformError} action=${hevc.action}")
                }
                if (error != null && original < 0) {
                    report("origin $scenario ${error.detail}")
                    original = error.ms
                    reason = error.detail?.substringBefore(" • ")?.takeIf { it.matches(Regex("Media3 [0-9]+")) } ?: "unclassified"
                }
                // Capture proof while both attempts still exist. The UI deliberately
                // expires completed attempts after 15 minutes, before this movie ends.
                if (!linked && engine == AndroidPlaybackEngine.Libmpv) {
                    linked = attempts.any { mpv -> mpv.engine == "libmpv" && attempts.any { exo ->
                        exo.session == mpv.session && exo.engine == "Media3" &&
                            exo.samples.any { it.event == PlaybackTraceEvent.ERROR }
                    } }
                    if (linked) report("linked $scenario t=$elapsed")
                }
                val position = sample.positionMs
                val audio = sample.audioPtsMs ?: sample.renderedAudio.toLong()
                val video = sample.estimatedFrame ?: sample.renderedFrames
                report("sample $scenario t=$elapsed engine=$engine position=$position audio=$audio video=$video dropped=${sample.droppedFrames} buffer=${sample.bufferedPositionMs-position} software=${sample.softwareVideo} error=$reason")
                if (seek == null && sample.isPlaying && position >= anchor - 2000) {
                    if (position > anchor + 2000) return@LaunchedEffect report("FAIL $scenario resume=$position")
                    seek = position
                }
                if (seek == null) {
                    if (elapsed > 45000) return@LaunchedEffect report("FAIL $scenario opening engine=$engine error=$reason t=$elapsed")
                    return@repeat
                }
                last?.let { prev ->
                    if (prev.positionMs >= position) stalled++
                    if (audio <= (prev.audioPtsMs ?: prev.renderedAudio.toLong()) ||
                        video <= (prev.estimatedFrame ?: prev.renderedFrames)) missing++
                    else if (first < 0) first = elapsed
                }
                last = sample
                if (stalled > 3) return@LaunchedEffect report("FAIL $scenario stalled at $position engine=$engine error=$reason")
                if (position >= finish) {
                    if (scenario == "tierRemote") {
                        runtime?.flushWatchProgress()
                        delay(1500)
                    }
                    val switched = engine == AndroidPlaybackEngine.Libmpv
                    val status = when {
                        sample.videoWidth != 1920 || sample.videoHeight != 1080 || missing != 0 || stalled != 0 ||
                            first < 0 || (torrent && route == null) || (full && !crossed) ||
                            (scenario == "tierRemote" && !sought) || runtime?.activeVideoId != key -> "FAIL"
                        !switched && original < 0 -> "DIRECT"
                        !switched || !linked || !reason.startsWith("Media3 400") || transition < 0 -> "FAIL"
                        else -> "PASS"
                    }
                    // Keep the strict checkpoint verdict. Observe the actual native EOF separately.
                    if (full) {
                        for (tick in 0..100) {
                            val end = snapshot
                            report("eof tick=$tick position=${end.positionMs} duration=${end.durationMs} audio=${end.audioPtsMs} video=${end.estimatedFrame} ended=${end.isEnded}")
                            if (end.isEnded) break
                            delay(50)
                        }
                    }
                    return@LaunchedEffect report("$status $scenario engine=$engine linked=$linked seek=$seek position=$position missing=$missing stalls=$stalled crossed=$crossed target=$anchor reason=$reason errorMs=$original switchMs=$transition avMs=$first tookMs=$elapsed")
                }
            }
            report("FAIL $scenario timeout engine=$engine position=${snapshot.positionMs} error=$reason")
        }
    }

    /** A real unsupported container, the persisted engine and the same screen used by the app. */
    @Composable
    private fun ScreenFixture(manual: Boolean) {
        val url = android.net.Uri.fromFile(java.io.File(filesDir, "downloads/fixture.nut")).toString()
        val args = fixtureRuntime(url).args
        val previous = remember { PlaybackAttemptTrace.recent().firstOrNull()?.session }
        NuvioTheme { PlayerScreenContent(args) }
        LaunchedEffect(Unit) {
            val settings = PlayerSettingsRepository.uiState.value
            if (settings.androidPlaybackEngine != AndroidPlaybackEngine.ExoPlayer || settings.autoSwitchPlaybackEngineOnError == manual)
                return@LaunchedEffect report("FAIL fixed preference unavailable")
            repeat(120) {
                delay(250)
                val current = PlaybackAttemptTrace.recent().filter { it.session != previous }
                val mpv = current.firstOrNull() ?: return@repeat
                val exo = current.firstOrNull { it.session == mpv.session && it.engine == "Media3" } ?: return@repeat
                if (exo.samples.any { it.event == PlaybackTraceEvent.ERROR } &&
                    mpv.engine == "libmpv" && mpv.samples.any { it.event == PlaybackTraceEvent.POSITION_ADVANCES }
                ) return@LaunchedEffect report("PASS production screen fixed Media3 error to MPV position event")
            }
            report("FAIL fixed screen no transition")
        }
    }

    @Composable
    private fun NativeFixture() {
        val url = android.net.Uri.fromFile(java.io.File(filesDir, "downloads/fixture.nut")).toString()
        val runtime = fixtureRuntime(url)
        val auto = resolveAutoPlaybackEngine(AndroidPlaybackEngine.Auto, null, null, null, null, null,
            emptyList(), null, url)
        val engine = runtime.playbackEngineOverride ?: auto
        LaunchedEffect(Unit) {
            repeat(108) {
                delay(250)
                if (failed) return@LaunchedEffect report("FAIL native engine=${runtime.playerController?.playbackEngine}")
                if (runtime.playerController?.playbackEngine == AndroidPlaybackEngine.Libmpv && snapshot.isPlaying &&
                    snapshot.videoWidth > 0 && snapshot.positionMs >= 2000 &&
                    runtime.playerController?.getAudioTracks()?.any { it.isSelected } == true
                ) return@LaunchedEffect report("PASS Auto Media3 to MPV position=${snapshot.positionMs} width=${snapshot.videoWidth} audioSelected=true")
            }
            report("FAIL native timeout engine=${runtime.playerController?.playbackEngine} position=${snapshot.positionMs}")
        }
        key(engine) {
            NuvioTheme {
                PlatformPlayerSurface(
                    sourceUrl = url, modifier = Modifier.fillMaxSize(), playbackEngine = engine,
                    onControllerReady = { runtime.playerController = it },
                    onSnapshot = { snapshot = it },
                    onError = { error ->
                        if (error != null && engine == (runtime.playbackEngineOverride ?: auto)) {
                            val incorrectFormat = runtime.playerController?.failedOnMediaFormat == true
                            if (!incorrectFormat || !runtime.maybeFailoverPlaybackEngine(formatFailure = true)) failed = true
                            else report("Media3 format error, switching to MPV")
                        }
                    },
                )
            }
        }
    }

    @Composable
    private fun CodecFixture(scenario: String) {
        val name = scenario.substringAfter('-')
        val remote = scenario.startsWith("range")
        val url = if (remote) "http://127.0.0.1:18080/$name.mkv"
            else android.net.Uri.fromFile(java.io.File(filesDir, "downloads/$name.mkv")).toString()
        LaunchedEffect(Unit) {
            var sought = !remote
            var start: PlayerPlaybackSnapshot? = null
            var last: PlayerPlaybackSnapshot? = null
            var checkpoints = 0
            repeat(480) {
                delay(250)
                val frame = snapshot
                if (failed) {
                    val detail = PlaybackAttemptTrace.recent().firstOrNull()?.samples?.lastOrNull { it.event == PlaybackTraceEvent.ERROR }?.detail
                    return@LaunchedEffect report("FAIL $scenario error at ${frame.positionMs} ${detail ?: "unclassified"}")
                }
                if (!sought && frame.positionMs > 1000 && frame.isPlaying) {
                    controller?.seekTo(247000)
                    sought = true
                } else if (sought && frame.isPlaying && frame.positionMs >= 245000) {
                    if (start == null) {
                        if (frame.positionMs > 249000 || frame.videoWidth != 1920 || frame.videoHeight != 1080)
                            return@LaunchedEffect report("FAIL $scenario seek=${frame.positionMs} width=${frame.videoWidth}")
                        start = frame
                        last = frame
                    }
                    val prev = last ?: return@repeat
                    if (frame.positionMs - prev.positionMs >= 5000) {
                        if (frame.renderedFrames <= prev.renderedFrames || frame.renderedAudio <= prev.renderedAudio)
                            return@LaunchedEffect report("FAIL $scenario no AV advance frames=${frame.renderedFrames} audio=${frame.renderedAudio}")
                        last = frame
                        checkpoints++
                        if (checkpoints >= 12) return@LaunchedEffect report(
                            "PASS $scenario seek=${start?.positionMs} end=${frame.positionMs} frames=${frame.renderedFrames} audio=${frame.renderedAudio} dropped=${frame.droppedFrames}"
                        )
                    }
                }
            }
            report("FAIL $scenario timeout position=${snapshot.positionMs}")
        }
        NuvioTheme {
            PlatformPlayerSurface(
                sourceUrl = url, modifier = Modifier.fillMaxSize(), playbackEngine = AndroidPlaybackEngine.ExoPlayer,
                initialPositionMs = if (remote) null else 247000L, initialPositionRequestKey = scenario,
                onControllerReady = { controller = it }, onSnapshot = { snapshot = it },
                onError = { if (it != null) failed = true },
            )
        }
    }

    @Composable
    private fun FormatFixture(root: String) {
        val clear = "http://127.0.0.1:18080"
        val files = remember {
            val clip = java.io.File(filesDir, "downloads/vod.mp4")
            val local = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", clip)
            listOf("$root/vod.m3u8", "$root/vod.mpd", "$clear/vod.mp4", "$root/generic", "$root/vod.m3u8",
                "$root/vod.mp4", local.toString(), "$clear/vod.ts", "$root/stable", "$root/stable")
        }
        val runtime = fixtureRuntime(files.first())
        var index by remember { mutableIntStateOf(0) }
        var resume by remember { mutableLongStateOf(0L) }
        val times = remember { mutableListOf<Long>() }
        LaunchedEffect(index) {
            val start = android.os.SystemClock.elapsedRealtime()
            repeat(88) {
                delay(250)
                if (failed) return@LaunchedEffect report("FAIL formats step=$index")
                val frame = snapshot
                val events = PlaybackAttemptTrace.recent().firstOrNull()?.samples.orEmpty().map { it.event }
                val target = when (index) {
                    0 -> 2600L // beyond the HLS discontinuity at 2s
                    1 -> maxOf(resume + 1200, 5400L) // beyond the second DASH period at 4s
                    else -> resume + 1200
                }
                if (frame.isPlaying && frame.positionMs >= target && frame.videoWidth > 0 &&
                    PlaybackTraceEvent.FIRST_FRAME in events && PlaybackTraceEvent.AUDIO_ADVANCES in events &&
                    controller?.getAudioTracks()?.any { it.isSelected } == true
                ) {
                    times += android.os.SystemClock.elapsedRealtime() - start
                    val samples = PlaybackAttemptTrace.recent().firstOrNull()?.samples.orEmpty()
                    val firstFrame = samples.firstOrNull { it.event == PlaybackTraceEvent.FIRST_FRAME }?.ms
                    val firstAudio = samples.firstOrNull { it.event == PlaybackTraceEvent.AUDIO_ADVANCES }?.ms
                    report("format=$index position=${frame.positionMs} elapsed=${times.last()} frameMs=$firstFrame audioMs=$firstAudio")
                    if (index == files.lastIndex) return@LaunchedEffect report("PASS formats position=${frame.positionMs} elapsedMs=$times")
                    val next = files[index + 1]
                    // Local grants are provided by FileProvider, never by a remote add-on.
                    if (next.startsWith("content:")) {
                        resume = frame.positionMs
                    } else {
                        val previous = runtime.activePlaybackKey
                        runtime.initialLoadCompleted = true
                        runtime.updatePlaybackSnapshot(frame)
                        val stream = StreamItem(name = "Fixture", url = next, addonName = "Test",
                            addonId = "fixture", streamType = if (index + 1 >= 8) "hls" else null)
                        runtime.playReplacementSource(stream, "https:///invalid", "fixture-vod")
                        if (runtime.activePlaybackKey != previous) return@LaunchedEffect report("FAIL invalid replacement")
                        runtime.playReplacementSource(stream, next, "fixture-vod")
                        if (runtime.activeSourceUrl != next || runtime.updatePlaybackSnapshot(PlayerPlaybackSnapshot(), previous))
                            return@LaunchedEffect report("FAIL stale snapshot")
                        resume = runtime.activeInitialPositionMs
                    }
                    snapshot = PlayerPlaybackSnapshot()
                    controller = null
                    index++
                    return@LaunchedEffect
                }
            }
            report("FAIL format timeout step=$index position=${snapshot.positionMs}")
        }
        val step = index
        key(step) {
            val local = files[step].startsWith("content:")
            val url = if (local) files[step] else runtime.activeSourceUrl
            val engine = resolveAutoPlaybackEngine(AndroidPlaybackEngine.Auto, "mal:1", null, null, null, null,
                emptyList(), null, url)
            NuvioTheme {
                PlatformPlayerSurface(
                    sourceUrl = url,
                    streamType = if (local) null else runtime.activeStreamType,
                    initialPositionMs = resume, initialPositionRequestKey = "vod-$step",
                    playbackEngine = engine, modifier = Modifier.fillMaxSize(),
                    onControllerReady = { if (index == step) controller = it },
                    onSnapshot = { if (index == step) snapshot = it },
                    onError = { if (index == step && it != null) failed = true },
                )
            }
        }
    }

    @Composable
    private fun FiltersFixture(root: String) {
        var stage by remember { mutableIntStateOf(0) }
        var results by remember { mutableIntStateOf(0) }
        var started by remember { mutableStateOf(false) }
        val streams = remember(results) {
            fun entry(label: String) = StreamItem(name = label, url = "$root/unused", addonName = "Fixture", addonId = "fixture")
            buildList {
                if (results < 2) add(entry("Dubbed 1080p"))
                add(entry("Unspecified"))
                if (results > 0) add(entry("Dubbed 720p"))
                repeat(102) { add(entry("Long release name with additional information $it")) }
            }.mapIndexed { i, stream -> stream.copy(url = "$root/unselected-$i") }
        }
        val state = StreamsUiState(
            requestToken = if (stage == 2) "episode-2" else "episode-1",
            groups = listOf(AddonStreamGroup(addonName = "Fixture", addonId = "fixture", streams = streams)),
            isAnyLoading = false,
        )
        LaunchedEffect(Unit) {
            while (!snapshot.isPlaying || snapshot.positionMs < 1500L) delay(100)
            started = true
            report("filters ready")
        }
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            PlatformPlayerSurface(
                sourceUrl = "$root/preview.mp4", modifier = Modifier.fillMaxWidth().height(100.dp),
                playbackEngine = AndroidPlaybackEngine.ExoPlayer,
                onControllerReady = { controller = it }, onSnapshot = { snapshot = it },
                onError = { if (it != null) report("FAIL filter media") },
            )
            if (!started) return@Column
            Row {
                Button(onClick = { results = 1 }) { Text("Append") }
                Button(onClick = { results = 2 }) { Text("Remove") }
                Button(onClick = { stage++; results = 0 }) { Text("Next panel") }
                Button(onClick = {
                    val attempts = PlaybackAttemptTrace.recent()
                    val position = snapshot.positionMs
                    val ok = snapshot.isPlaying && position > 3000 && attempts.size == 1 &&
                        attempts.single().samples.none { it.event == PlaybackTraceEvent.SOURCE_CONFIRMED }
                    report(if (ok) "PASS filters position=$position attempts=1" else "FAIL media changed")
                }) { Text("Check media") }
            }
            if (stage == 0) {
                StreamList(state, false, false, { _, _, _ -> report("FAIL selection") }, {}, null, null)
            } else {
                PlayerStreamList(state, onStreamSelected = { report("FAIL selection") })
            }
        }
    }

    @Composable
    private fun LiveFixture(historyOnly: Boolean, root: String) {
        val channel = remember { LivePlaybackChannel(ProfileRepository.activeProfileId) }
        var source by remember { mutableStateOf("liveA") }
        LaunchedEffect(Unit) {
            if (historyOnly) {
                val stored = LivePlaybackTrace.latest()
                val complete = stored?.attempts == 2 && stored.incidents.lastOrNull()?.kind == LiveTraceEvent.Closed
                val recent = PlaybackAttemptTrace.recent().take(2)
                val grouped = recent.size == 2 && recent.map { it.session }.distinct().size == 1 &&
                    recent.all { attempt -> attempt.samples.any { it.event == PlaybackTraceEvent.FIRST_FRAME } }
                PlaybackAttemptTrace.clear()
                delay(500)
                val cleared = PlaybackAttemptTrace.recent().isEmpty()
                return@LaunchedEffect report(
                    if (complete && grouped && cleared) "PASS history after restart, grouped frames and clear"
                    else "FAIL history live=$complete grouped=$grouped cleared=$cleared"
                )
            }
            repeat(320) {
                delay(250)
                val trace = LivePlaybackTrace.latest() ?: return@repeat
                val frames = trace.incidents.filter { it.kind == LiveTraceEvent.FirstFrame }
                val stall = trace.incidents.firstOrNull { it.kind == LiveTraceEvent.Rebuffer && it.closedBy == LiveTraceEvent.Playing }
                if (it % 16 == 0) report("attempts=${trace.attempts} frames=${frames.size} rebuffer=${stall?.durationMs}")
                if (stall == null || !snapshot.isPlaying) return@repeat
                if (source == "liveA") {
                    LivePlaybackTrace.userAction(LiveTraceEvent.ConfirmSource)
                    source = "liveB"
                } else if (trace.attempts == 2 && frames.map { it.attempt }.distinct().size == 2 &&
                    trace.samples.map { it.attempt }.distinct().size == 2 &&
                    trace.samples.last().let { it.playing && it.positionMs > 0 && it.bufferedAheadMs > 0 }) {
                    val last = trace.samples.last()
                    val audio = trace.incidents.count { it.kind == LiveTraceEvent.AudioAdvance }
                    LivePlaybackTrace.finish(channel)
                    delay(1500)
                    return@LaunchedEffect report("PASS attempts=2 frames=2 rebufferMs=${stall.durationMs} audioEvents=$audio position=${last.positionMs} ahead=${last.bufferedAheadMs}")
                }
            }
            report("FAIL live timeout")
        }
        if (!historyOnly) NuvioTheme {
            CompositionLocalProvider(LocalLivePlaybackChannel provides channel) {
                key(source) {
                    PlatformPlayerSurface(
                        sourceUrl = "$root/$source.m3u8",
                        streamType = "hls",
                        playbackEngine = AndroidPlaybackEngine.ExoPlayer,
                        modifier = Modifier.fillMaxSize(),
                        onControllerReady = { controller = it },
                        onSnapshot = { snapshot = it },
                        onError = { if (it != null) report("FAIL live playback") },
                    )
                }
            }
        }
    }

    @Composable
    private fun ManifestFixture(root: String, scenario: String) {
        val channel = remember { LivePlaybackChannel(ProfileRepository.activeProfileId) }
        val dash = scenario == "manifestDash"
        val short = scenario == "manifestBrief"
        val permanent = scenario == "manifestDown"
        val recoveries = if (scenario == "manifestTwice") 2 else 1
        LaunchedEffect(Unit) {
            val previous = LivePlaybackTrace.latest()?.session
            val proof = mutableMapOf<Int, String>()
            repeat(1040) { tick ->
                delay(250)
                val trace = LivePlaybackTrace.latest() ?: return@repeat
                if (trace.session == previous) return@repeat
                val errors = trace.incidents.filter { it.resource == LiveResource.Manifest && it.code in listOf(404, 410) }
                val ready = trace.incidents.filter { it.kind == LiveTraceEvent.ManifestReady }
                val reloads = trace.incidents.count { it.kind == LiveTraceEvent.ManifestReload }
                val starts = trace.incidents.count { it.kind == LiveTraceEvent.FirstFrame }
                val audio = trace.incidents.count { it.kind == LiveTraceEvent.AudioAdvance }
                val codes = trace.incidents.filter { it.kind == LiveTraceEvent.Error }.map { it.code }
                val summary = "terminalCodes=$codes attempts=${trace.attempts} errors=${errors.size} reloads=$reloads ready=${ready.map { it.detail }} frames=$starts audio=$audio"
                if (tick % 32 == 0) {
                    val sample = trace.samples.lastOrNull()
                    report("monitor $summary attempt=${sample?.attempt} video=${sample?.videoFrames} sound=${sample?.audioBuffers}")
                }
                if (failed) {
                    val bounded = permanent && reloads == 1 && errors.size >= 2 &&
                        trace.incidents.any { it.kind == LiveTraceEvent.ManifestRenew }
                    return@LaunchedEffect report(if (bounded) "PASS bounded $summary" else "FAIL terminal $summary")
                }
                if (short && errors.size == 1 && reloads == 0 && snapshot.isPlaying &&
                    trace.samples.last().offsetMs >= errors.last().offsetMs + 5000 && audio > 0 && starts > 0
                ) return@LaunchedEffect report("PASS transient $summary")
                for (event in ready) {
                    if (event.attempt in proof) continue
                    val samples = trace.samples.filter { it.attempt == event.attempt && it.offsetMs >= event.offsetMs && it.playing }
                    val first = samples.firstOrNull() ?: continue
                    val last = samples.last()
                    val elapsed = last.offsetMs - first.offsetMs
                    val video = (last.videoFrames ?: 0) - (first.videoFrames ?: continue)
                    val sound = (last.audioBuffers ?: 0) - (first.audioBuffers ?: continue)
                    if (elapsed >= 60_000 && video > 500 && sound > 500 &&
                        samples.zipWithNext().all { (x, y) ->
                            y.offsetMs - x.offsetMs < 8000 &&
                                (y.videoFrames ?: 0) > (x.videoFrames ?: 0) && (y.audioBuffers ?: 0) > (x.audioBuffers ?: 0)
                        }
                    ) {
                        proof[event.attempt] = "ms=$elapsed video=$video audio=$sound"
                        report("progress ${proof[event.attempt]}")
                    }
                }
                if (proof.size == recoveries && starts >= recoveries + 1 && audio >= recoveries + 1 &&
                    errors.isNotEmpty() && reloads == recoveries && snapshot.isPlaying
                ) return@LaunchedEffect report("PASS $summary $proof")
            }
            report("FAIL recovery timeout")
        }
        NuvioTheme {
            CompositionLocalProvider(LocalLivePlaybackChannel provides channel) {
                PlatformPlayerSurface(
                    sourceUrl = if (dash) "$root/entry.mpd?sig=entry" else "$root/liveA.m3u8?sig=entry",
                    sourceHeaders = mapOf("X-Provider" to "fixture"),
                    streamType = if (dash) "dash" else "hls",
                    playbackEngine = AndroidPlaybackEngine.ExoPlayer,
                    modifier = Modifier.fillMaxSize(),
                    onControllerReady = { controller = it },
                    onSnapshot = { snapshot = it },
                    onError = { if (it != null) failed = true },
                )
            }
        }
    }

    // Emulator-only exercise, fixed loopback media. No configurable URL or account.
    private suspend fun exerciseOfflineTransfer() {
        val repo = com.nuvio.app.features.downloads.DownloadsRepository
        val key = "fixture-vod-comparison"
        val result = repo.enqueueFromStream(
            "movie", key, key, "movie", "Offline fixture", null, null, null, null, null, null, null,
            com.nuvio.app.features.streams.StreamItem(url = "https://localhost:18443/offline.mp4",
                name = "Offline fixture", addonName = "Local", addonId = "embedded"),
            offlineLanguage = "",
        )
        report("offline start=$result")
        var progress = -1L
        repeat(100) {
            delay(500L)
            val item = repo.uiState.value.items.firstOrNull { it.videoId == key } ?: return
            if (progress != item.downloadedBytes || item.status.name != "Downloading") {
                progress = item.downloadedBytes
                report("offline state=${item.status} bytes=$progress")
            }
            if (item.status == com.nuvio.app.features.downloads.DownloadStatus.Completed ||
                item.status == com.nuvio.app.features.downloads.DownloadStatus.Failed) return
        }
    }

    // An invalid response must release the slot before a different movie can use it.
    private suspend fun exerciseRedirectQueue() {
        for (path in listOf("missing", "denied", "compat", "upgrade")) {
            val key = "fixture-offline-$path"
            val base = if (path == "compat") "https://localhost:18443" else "http://127.0.0.1:18080"
            val result = DownloadsRepository.enqueueFromStream(
                "movie", key, key, "movie", "Local fixture", null, null, null, null, null, null, null,
                StreamItem(url = "$base/offline-$path.mp4",
                    name = "Offline fixture", addonName = "Local", addonId = "embedded"),
                httpConsent = path != "compat", offlineLanguage = "",
            )
            report("queue start=$path result=$result")
            val item = kotlinx.coroutines.withTimeoutOrNull(60_000L) {
                DownloadsRepository.uiState.first { state ->
                    state.items.any { it.videoId == key && it.status != DownloadStatus.Downloading }
                }.items.single { it.videoId == key }
            } ?: return report("FAIL queue timeout=$path")
            report("queue end=$path state=${item.status} bytes=${item.downloadedBytes}")
            if (path == "missing" && (item.status != DownloadStatus.Failed || item.downloadedBytes != 0L)) {
                return report("FAIL queue accepted invalid redirect")
            }
            if (path == "denied" && (item.status != DownloadStatus.Failed ||
                    item.downloadedBytes != 1_200_000L || "403" !in item.errorMessage.orEmpty())) {
                return report("FAIL queue lost partial or unexpected denial")
            }
            if (path == "compat") {
                val uri = DownloadsRepository.playableLocalFileUri(item)
                if (item.status != DownloadStatus.Completed || uri == null || !uri.startsWith("file:")) {
                    return report("FAIL queue compatibility")
                }
                val digest = offlineDigest(java.io.File(java.net.URI(uri)))
                report("queue compat sha=$digest")
            }
            if (path == "upgrade" && item.status != DownloadStatus.Completed) {
                return report("FAIL queue upgrade")
            }
        }
        report("PASS queue")
    }

    private suspend fun offlineDigest(file: java.io.File) = withContext(Dispatchers.IO) {
        val hash = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
            }
        }
        hash.digest().joinToString("") { "%02x".format(it) }
    }

    // The host has stopped the process and removed both reverse ports. Reopen the persisted item.
    @Composable
    private fun SavedDownloadFixture() {
        var source by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            DownloadsRepository.ensureLoaded()
            val item = DownloadsRepository.uiState.value.items.singleOrNull { it.videoId == "fixture-offline-upgrade" }
                ?: return@LaunchedEffect report("FAIL saved missing")
            val uri = DownloadsRepository.playableLocalFileUri(item)
                ?: return@LaunchedEffect report("FAIL saved not playable")
            if (!uri.startsWith("file:")) return@LaunchedEffect report("FAIL saved not local")
            val file = java.io.File(java.net.URI(uri))
            val digest = offlineDigest(file)
            report("saved bytes=${file.length()} sha=$digest")
            source = androidx.core.content.FileProvider.getUriForFile(
                this@PlaybackFixtureActivity, "$packageName.fileprovider", file,
            ).toString()
            repeat(120) {
                delay(250)
                if (failed) return@LaunchedEffect report("FAIL saved playback")
                val trace = PlaybackAttemptTrace.recent().firstOrNull()?.samples.orEmpty().map { it.event }
                if (snapshot.isPlaying && snapshot.positionMs >= 3000 && snapshot.videoWidth > 0 &&
                    PlaybackTraceEvent.FIRST_FRAME in trace && PlaybackTraceEvent.AUDIO_ADVANCES in trace &&
                    controller?.getAudioTracks()?.any { it.isSelected } == true
                ) return@LaunchedEffect report("PASS saved position=${snapshot.positionMs}")
            }
            report("FAIL saved timeout")
        }
        source?.let { url ->
            NuvioTheme {
                PlatformPlayerSurface(
                    sourceUrl = url, modifier = Modifier.fillMaxSize(), playbackEngine = AndroidPlaybackEngine.ExoPlayer,
                    onControllerReady = { controller = it }, onSnapshot = { snapshot = it },
                    onError = { if (it != null) failed = true },
                )
            }
        }
    }

    private fun report(value: String) { Log.w("NuvioFixture", value) }
}
