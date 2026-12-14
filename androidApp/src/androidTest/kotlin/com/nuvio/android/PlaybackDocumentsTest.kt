package com.nuvio.android

import android.app.UiAutomation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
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
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private val videoUri = DocumentsContract.buildDocumentUri("com.nuvio.fixture.documents", "clip")

/** Read-only test asset. No files or paths are selected by the caller. */
class PlaybackDocuments : DocumentsProvider() {
    override fun onCreate() = true
    override fun queryRoots(projection: Array<out String>?) =
        MatrixCursor(projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))
    override fun queryChildDocuments(parent: String, projection: Array<out String>?, order: String?) =
        MatrixCursor(projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID))
    override fun queryDocument(id: String, projection: Array<out String>?) =
        MatrixCursor(projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE)).apply {
            require(id == "clip")
            newRow().add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, id)
                .add(DocumentsContract.Document.COLUMN_MIME_TYPE, "video/mp4")
        }
    override fun openDocument(id: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        require(id == "clip" && mode == "r")
        val file = File(requireNotNull(context).cacheDir, "clip.mp4")
        requireNotNull(context).assets.open("subtitles/video.mp4").use { file.outputStream().use(it::copyTo) }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
}

class PlaybackGrant : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val flag = Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (intent.action == "fixture.grant") context.grantUriPermission("com.nuviodebug.com", videoUri, flag)
        else context.revokeUriPermission(videoUri, flag)
    }
}

@RunWith(AndroidJUnit4::class)
class PlaybackDocumentsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun readRotatePauseRevokeAndDenyReopen() {
        val test = InstrumentationRegistry.getInstrumentation()
        val automation = test.uiAutomation
        val receiver = test.context.packageName + "/com.nuvio.android.PlaybackGrant"
        fun permission(action: String) {
            val fd = automation.executeShellCommand("am broadcast --include-stopped-packages -n $receiver -a fixture.$action")
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
        }
        val visible = mutableStateOf(true)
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
            permission("revoke")
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
            PlayerSettingsRepository.setAndroidLibmpvHardwareDecodingEnabled(hardware)
        }
    }
}
