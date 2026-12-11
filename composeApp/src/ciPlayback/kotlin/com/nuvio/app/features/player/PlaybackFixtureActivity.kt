package com.nuvio.app.features.player

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.addons.fetchPlaybackAddonStreamsResponse
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.delay

/** Only compiled into the throwaway internal APK. Requests cannot be configured by the caller. */
class PlaybackFixtureActivity : ComponentActivity() {
    private var controller: PlayerEngineController? = null
    private var snapshot = PlayerPlaybackSnapshot()
    private var failed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scenario = intent.getStringExtra("scenario")
        val mode = when (scenario) {
            "always", "late", "revoke" -> PlaybackHttpMode.AlwaysAllow
            "block" -> PlaybackHttpMode.Block
            "accept", "cancel" -> PlaybackHttpMode.Ask
            else -> return finish()
        }
        val root = "https://localhost:18443"
        val expectBlock = scenario == "block" || scenario == "cancel"
        val path = if (scenario == "late") "secure" else "initial"
        setContent {
            var prepared by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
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

    private fun report(value: String) { Log.w("NuvioFixture", value) }
}
