package com.nuvio.android

import android.app.UiAutomation
import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.app.features.player.AndroidPlaybackEngine
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.player.PlayerSettingsRepository
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private val videoUri = DocumentsContract.buildDocumentUri("com.nuvio.fixture.documents", "clip")

@RunWith(AndroidJUnit4::class)
class PlaybackDocumentsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun readRotatePauseRevokeAndDenyReopen() {
        val test = InstrumentationRegistry.getInstrumentation()
        val automation = test.uiAutomation
        val receiver = test.context.packageName + "/com.nuvio.android.PlaybackGrant"
        fun permission(action: String) {
            val fd = automation.executeShellCommand("am broadcast --user 0 --include-stopped-packages -n $receiver -a fixture.$action")
            val result = ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
            check("result=42" in result) { "Missing receiver confirmation" }
        }
        val visible = mutableStateOf(false)
        val url = videoUri.toString()
        var player: PlayerEngineController? = null
        var sample = PlayerPlaybackSnapshot()
        var denied = false
        PlayerSettingsRepository.ensureLoaded()
        val hardware = PlayerSettingsRepository.uiState.value.androidLibmpvHardwareDecodingEnabled
        try {
            permission("grant")
            require(DocumentsContract.isDocumentUri(test.targetContext, videoUri))
            test.targetContext.contentResolver.openFileDescriptor(videoUri, "r").use { check(it != null) }
            PlayerSettingsRepository.setAndroidLibmpvHardwareDecodingEnabled(false)
            compose.setContent {
                if (visible.value) PlatformPlayerSurface(
                    sourceUrl = url, modifier = Modifier.fillMaxSize(),
                    playbackEngine = AndroidPlaybackEngine.Libmpv, playWhenReady = true,
                    onControllerReady = { player = it }, onSnapshot = { sample = it },
                    onError = { if (it != null) denied = true },
                )
            }
            compose.runOnIdle { visible.value = true }
            compose.waitUntil(20000) { compose.runOnIdle { sample.isPlaying && sample.positionMs > 1200 } }
            compose.runOnIdle {
                check(!denied && player!!.canReadContent(url))
                player!!.pause()
                player!!.seekTo(10000)
            }
            compose.waitUntil(10000) { compose.runOnIdle { !sample.isPlaying && sample.positionMs in 9500..10500 } }
            val initial = compose.activity.resources.configuration.orientation
            automation.setRotation(if (initial == Configuration.ORIENTATION_PORTRAIT)
                UiAutomation.ROTATION_FREEZE_90 else UiAutomation.ROTATION_FREEZE_0)
            compose.waitUntil(10000) { compose.activity.resources.configuration.orientation != initial }
            compose.runOnIdle {
                check(!sample.isPlaying && sample.positionMs in 9500..10500)
                player!!.play()
            }
            compose.waitUntil(12000) { compose.runOnIdle { sample.isPlaying && sample.positionMs > 12000 } }
            permission("revoke")
            compose.runOnIdle {
                check(!player!!.canReadContent(url) && !denied)
                visible.value = false
            }
            compose.waitForIdle()
            compose.runOnIdle { player = null; visible.value = true }
            compose.waitUntil(5000) { compose.runOnIdle { denied && player == null } }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            permission("revoke")
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
            PlayerSettingsRepository.setAndroidLibmpvHardwareDecodingEnabled(hardware)
        }
    }
}
