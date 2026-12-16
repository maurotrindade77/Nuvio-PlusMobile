package com.nuvio.android

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.AndroidPlaybackEngine
import com.nuvio.app.features.player.AndroidLibmpvVideoOutput
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.SubtitleAppearance
import com.nuvio.app.features.player.SubtitleStyleState
import com.nuvio.app.features.streams.StreamSubtitle
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class SubtitlePlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun exoPlayerStylesAndClearsTimedCaptions() = exercise(AndroidPlaybackEngine.ExoPlayer)
    @Test fun libmpvStylesAndClearsTimedCaptions() {
        // Match MpvSurfaceTest on the software-rendered CI device. A stalled hardware
        // decoder can report the seek target without ever rendering its first frame.
        PlayerSettingsRepository.ensureLoaded()
        val hardware = PlayerSettingsRepository.uiState.value.androidLibmpvHardwareDecodingEnabled
        val output = PlayerSettingsRepository.uiState.value.androidLibmpvVideoOutput
        try {
            PlayerSettingsRepository.setAndroidLibmpvHardwareDecodingEnabled(false)
            // Match the production default and the renderer used by MpvSurfaceTest.
            PlayerSettingsRepository.setAndroidLibmpvVideoOutput(AndroidLibmpvVideoOutput.GpuNext)
            exercise(AndroidPlaybackEngine.Libmpv)
        } finally {
            PlayerSettingsRepository.setAndroidLibmpvVideoOutput(output)
            PlayerSettingsRepository.setAndroidLibmpvHardwareDecodingEnabled(hardware)
        }
    }

    // Separate instrumentation invocation per cell. Retain the original timed cue test.
    @Test fun mpvClockMatrix() {
        val args = InstrumentationRegistry.getArguments()
        val variant = args.getString("variant") ?: "none"
        val paused = args.getString("paused") != "false"
        val hardware = args.getString("hardware") == "true"
        val gpu = AndroidLibmpvVideoOutput.valueOf(args.getString("gpu") ?: "GpuNext")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.cacheDir, "mpv-matrix").apply { mkdirs() }
        fun asset(name: String): String {
            val file = File(directory, name)
            instrumentation.context.assets.open("subtitles/$name").use { input ->
                file.outputStream().use(input::copyTo)
            }
            return Uri.fromFile(file).toString()
        }
        val movie = asset("video.mp4")
        val captions = if (variant == "none") emptyList() else listOf(
            StreamSubtitle(asset("captions.srt"), "en", "Captions"),
            StreamSubtitle(asset("styled.ass"), "en", "Styled"),
        )
        PlayerSettingsRepository.ensureLoaded()
        val old = PlayerSettingsRepository.uiState.value
        var snapshot = PlayerPlaybackSnapshot()
        var controller: PlayerEngineController? = null
        // Install the empty composition first. The player should be entered by a normal
        // recomposition after the test activity has finished dispatching its initial lifecycle.
        val mounted = mutableStateOf(false)
        try {
            PlayerSettingsRepository.setAndroidLibmpvVideoOutput(gpu)
            PlayerSettingsRepository.setAndroidLibmpvHardwareDecodingEnabled(hardware)
            compose.setContent {
                if (!mounted.value) return@setContent
                NuvioTheme {
                    PlatformPlayerSurface(
                        sourceUrl = movie, externalSubtitles = captions, modifier = Modifier.fillMaxSize(),
                        playbackEngine = AndroidPlaybackEngine.Libmpv, playWhenReady = !paused,
                        onControllerReady = { controller = it },
                        onSnapshot = {
                            check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                                "MPV snapshot delivered off the Android UI thread"
                            }
                            snapshot = it
                        },
                        onError = { check(it == null) },
                    )
                }
            }
            compose.runOnIdle { mounted.value = true }
            compose.waitUntil(20_000) {
                compose.runOnIdle { snapshot.durationMs > 15000 && controller?.getSubtitleTracks()?.size == captions.size }
            }
            if (paused) awaitMpvFrame()
            val start = compose.runOnIdle {
                val label = if (variant == "srt") "Captions" else "Styled"
                if (variant != "none") controller!!.selectSubtitleTrack(if (variant == "off") -1 else
                    controller!!.getSubtitleTracks().first { it.label.contains(label) }.index)
                if (paused) controller!!.play()
                snapshot.positionMs
            }
            compose.waitUntil(12_000) { compose.runOnIdle { snapshot.positionMs >= start + 500 } }
        } finally {
            android.util.Log.i("MpvTrial", "position=${snapshot.positionMs} playing=${snapshot.isPlaying} size=${snapshot.videoWidth}x${snapshot.videoHeight}")
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
            PlayerSettingsRepository.setAndroidLibmpvVideoOutput(old.androidLibmpvVideoOutput)
            PlayerSettingsRepository.setAndroidLibmpvHardwareDecodingEnabled(old.androidLibmpvHardwareDecodingEnabled)
        }
    }

    private var diagnostic: () -> String = { "" }

    private fun exercise(engine: AndroidPlaybackEngine) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.cacheDir, "subtitle-test").apply { mkdirs() }
        val fontFile = File(instrumentation.targetContext.filesDir, "subtitle-fonts/custom-${UUID.randomUUID()}")
        fontFile.parentFile!!.mkdirs()
        instrumentation.targetContext.assets.open("composeResources/nuvio.composeapp.generated.resources/font/jetbrains_sans_regular.ttf").use { input ->
            fontFile.outputStream().use(input::copyTo)
        }
        val mounted = mutableStateOf(false)
        try {
            listOf("video.mp4", "captions.srt", "styled.ass").forEach { name ->
                instrumentation.context.assets.open("subtitles/$name").use { input ->
                    File(directory, name).outputStream().use(input::copyTo)
                }
            }
            var controller: PlayerEngineController? = null
            var snapshot = PlayerPlaybackSnapshot()
            var error: String? = null
            diagnostic = {
                compose.runOnIdle {
                    val selected = controller?.getSubtitleTracks()?.filter { it.isSelected }?.map { it.formatBadge }
                    "engine=$engine positionMs=${snapshot.positionMs} playing=${snapshot.isPlaying} loading=${snapshot.isLoading} size=${snapshot.videoWidth}x${snapshot.videoHeight} failed=${error != null} selected=$selected"
                }
            }
            val style = SubtitleStyleState(
                fontSizeSp = 28,
                backgroundColor = Color.Black.copy(alpha = 0.65f),
                appearance = SubtitleAppearance("serif", 16, true, 80, 3),
            )
            compose.setContent {
                if (!mounted.value) return@setContent
                NuvioTheme {
                    PlatformPlayerSurface(
                        sourceUrl = Uri.fromFile(File(directory, "video.mp4")).toString(),
                        externalSubtitles = listOf(
                            StreamSubtitle(Uri.fromFile(File(directory, "captions.srt")).toString(), "en", "Captions"),
                            StreamSubtitle(Uri.fromFile(File(directory, "styled.ass")).toString(), "en", "Styled"),
                        ),
                        modifier = Modifier.fillMaxSize().background(Color.Black),
                        playbackEngine = engine,
                        playWhenReady = false,
                        onControllerReady = { controller = it; it.applySubtitleStyle(style) },
                        onSnapshot = { snapshot = it },
                        onError = { error = it },
                    )
                }
            }
            compose.runOnIdle { mounted.value = true }
            compose.waitUntil(30_000) {
                compose.runOnIdle { snapshot.durationMs > 15_000 && controller?.getSubtitleTracks()?.size == 2 }
            }
            if (engine == AndroidPlaybackEngine.Libmpv) {
                // FILE_LOADED and the external track list precede the first rendered frame.
                // Verify the paused fixture reached the surface before selecting and playing.
                awaitMpvFrame()
            }
            compose.runOnIdle {
                assertNull(error)
                controller!!.selectSubtitleTrack(controller!!.getSubtitleTracks().first { it.label.contains("Captions") }.index)
                // Observe the first timed cue from the start. The reselect case below
                // independently exercises a seek back into this same cue.
                controller!!.play()
            }
            if (engine == AndroidPlaybackEngine.Libmpv) {
                try {
                    compose.waitUntil(12_000) { compose.runOnIdle { snapshot.positionMs >= 500L } }
                } catch (timeout: Throwable) {
                    val stalled = diagnostic()
                    // Diagnose whether a stalled audio device holds the clock. A diagnostic
                    // retry never substitutes for the original assertion.
                    compose.runOnIdle { controller!!.selectAudioTrack(-1) }
                    val advanced = runCatching {
                        compose.waitUntil(6_000) { compose.runOnIdle { snapshot.positionMs > 800L } }
                    }.isSuccess
                    throw AssertionError("MPV stalled, advancesWithoutAudio=$advanced $stalled", timeout)
                }
            }
            awaitText("First caption", "initial local caption")
            if (engine == AndroidPlaybackEngine.Libmpv) {
                android.util.Log.i("MpvTrial", "stage=first-caption position=${snapshot.positionMs} audio=${snapshot.audioPtsMs}")
            }
            compose.waitUntil(10_000) { compose.runOnIdle { !snapshot.isLoading } }
            compose.waitUntil(10_000) { compose.runOnIdle { snapshot.positionMs >= 3_400 } }
            compose.runOnIdle { controller!!.pause() }
            compose.onNodeWithText("First caption").assertIsDisplayed()
            screenshot("${engine.name}-rounded.png")
            compose.runOnIdle { controller!!.applySubtitleStyle(style.copy(outlineEnabled = false, appearance = style.appearance.copy(fontId = fontFile.name))) }
            screenshot("${engine.name}-custom-font.png")
            compose.runOnIdle { controller!!.applySubtitleStyle(style.copy(appearance = style.appearance.copy(fontId = "mono", backgroundRadius = 0))) }
            compose.onNodeWithText("First caption").assertIsDisplayed()
            screenshot("${engine.name}-square.png")
            compose.runOnIdle { controller!!.seekTo(6_000); controller!!.play() }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("First caption").fetchSemanticsNodes().isEmpty() }
            if (engine == AndroidPlaybackEngine.Libmpv) android.util.Log.i("MpvTrial", "stage=cleared")
            compose.runOnIdle { controller!!.seekTo(9_000) }
            awaitText("A longer line that wraps with larger fonts.\nSecond line with café and 日本語.")
            screenshot("${engine.name}-multiline.png")
            compose.runOnIdle { controller!!.seekTo(13_500); controller!!.play() }
            awaitText("مرحبا بالعالم")
            compose.runOnIdle { controller!!.pause() }
            screenshot("${engine.name}-rtl.png")
            compose.runOnIdle { controller!!.selectSubtitleTrack(-1) }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("مرحبا بالعالم", substring = true).fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle {
                controller!!.selectSubtitleTrack(controller!!.getSubtitleTracks().first { it.label.contains("Captions") }.index)
                controller!!.seekTo(3_000)
                controller!!.play()
            }
            awaitText("First caption", "reselect local caption")
            compose.runOnIdle { controller!!.pause() }
            compose.runOnIdle { controller!!.applySubtitleStyle(SubtitleStyleState.DEFAULT) }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("First caption").fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle {
                controller!!.applySubtitleStyle(style)
                controller!!.selectSubtitleTrack(controller!!.getSubtitleTracks().first { it.label.contains("Styled") }.index)
                controller!!.seekTo(3_000)
                controller!!.play()
            }
            compose.waitUntil(10_000) { compose.runOnIdle { snapshot.positionMs in 3_500..7_000 } }
            compose.runOnIdle { controller!!.pause() }
            compose.onNodeWithText("Styled caption at the top", substring = true).assertDoesNotExist()
            screenshot("${engine.name}-ass.png")
            withSubtitleServer(File(directory, "captions.srt").readBytes()) { url ->
                compose.runOnIdle {
                    controller!!.setSubtitleUri(url)
                    controller!!.seekTo(3_000)
                    controller!!.play()
                }
                awaitText("First caption", "attach HTTP caption")
                compose.runOnIdle { controller!!.pause() }
                screenshot("${engine.name}-addon.png")
                compose.runOnIdle { controller!!.setSubtitleDelayMs(5_000) }
                compose.waitUntil(10_000) { compose.onAllNodesWithText("First caption").fetchSemanticsNodes().isEmpty() }
                compose.runOnIdle { controller!!.setSubtitleDelayMs(0) }
                awaitText("First caption", "restore caption after delay")
                compose.runOnIdle { controller!!.clearExternalSubtitle() }
                compose.waitUntil(10_000) { compose.onAllNodesWithText("First caption").fetchSemanticsNodes().isEmpty() }
            }
            compose.runOnIdle { assertNull(error) }
        } finally {
            compose.runOnIdle { mounted.value = false }
            compose.waitForIdle()
            fontFile.delete()
        }
    }

    private fun awaitMpvFrame() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        try {
            compose.waitUntil(15_000) {
                val frame = automation.takeScreenshot() ?: return@waitUntil false
                try {
                    val pixel = frame.getPixel(frame.width / 2, frame.height / 2)
                    android.graphics.Color.red(pixel) in 95..130 &&
                        android.graphics.Color.green(pixel) in 115..150 &&
                        android.graphics.Color.blue(pixel) in 125..160
                } finally {
                    frame.recycle()
                }
            }
        } catch (failure: Throwable) {
            throw AssertionError("First frame missing before subtitle selection ${diagnostic()}", failure)
        }
    }

    private fun awaitText(text: String, phase: String = text) {
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: Throwable) {
            screenshot("failure.png")
            throw AssertionError("Expected $text during $phase ${diagnostic()}\n${compose.onRoot(useUnmergedTree = true).printToString()}", error)
        }
    }

    private fun withSubtitleServer(body: ByteArray, block: (String) -> Unit) {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (!server.isClosed) server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: application/x-subrip\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body)
                            flush()
                        }
                    }
                }
            }
            block("http://127.0.0.1:${server.localPort}/captions.srt")
        }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        Thread.sleep(250)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "subtitle-tests").apply { mkdirs() }
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            File(directory, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
