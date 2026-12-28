package com.nuvio.app.features.settings

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.nuvio.app.MobileUsage
import com.nuvio.app.Visit
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.PlaybackLogs
import com.nuvio.app.features.player.PlayerControlActions
import com.nuvio.app.features.player.PlayerLayoutMetrics
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.player.PlayerResizeMode
import com.nuvio.app.playbackOwner
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en-rUS-w360dp-h740dp")
class PlaybackLogSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun expandedControlsKeepMarkSeparateFromIntroSubmission() {
        var marks = 0
        var submissions = 0
        compose.setContent {
            NuvioTheme {
                PlayerControlActions(
                    playbackSnapshot = PlayerPlaybackSnapshot(), displayedPositionMs = 0L,
                    showRemainingTime = false, onRuntimeClick = {}, metrics = PlayerLayoutMetrics.fromWidth(360.dp),
                    resizeMode = PlayerResizeMode.Fit, onSubtitleClick = {}, onSubtitleLongClick = {}, onAudioClick = {},
                    onSourcesClick = {}, onEpisodesClick = null, onChaptersClick = null, onNextEpisodeClick = null,
                    onSpeedClick = {}, onResizeModeClick = {}, onVideoSettingsClick = null,
                    onOpenInExternalPlayer = null, onStreamInfoClick = {},
                    onMarkLogClick = { marks++ }, onSubmitIntroClick = { submissions++ }, onInteraction = {},
                )
            }
        }
        compose.onNodeWithContentDescription("More controls").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Mark an issue in the log").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, marks)
            assertEquals(0, submissions)
        }
    }

    @Test fun labelsRequireOptInAndClearingOnlyRemovesTheLog() {
        PlaybackLogs.initialize(RuntimeEnvironment.getApplication())
        val owner = playbackOwner()
        val previous = MobileUsage.data.value
        val visits = (1..2).map {
            Visit(UUID.randomUUID().toString(), "key$it", "Example $it", "Test provider", "Filmes", it.toLong())
        }
        try {
            runBlocking {
                assertTrue(PlaybackLogs.clearFor(owner))
                visits.forEach {
                    val recorder = PlaybackLogs.open(owner, it, null)
                    recorder.begin("Media3", "https://example.org/movie", "HTTPS")
                    assertTrue(recorder.mark())
                    recorder.close()
                }
                assertEquals(2, PlaybackLogs.recent(owner)!!.size)
            }
            MobileUsage.data.value = previous.update(owner) { it.copy(history = visits) }
            compose.setContent { NuvioTheme { PlaybackLogSettings(isTablet = false) } }
            compose.onNodeWithText("Playback logs").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText("Show names").fetchSemanticsNodes().isNotEmpty() }
            fun label() = compose.onNodeWithText("Test provider", substring = true)
            label().assertDoesNotExist()
            compose.onNodeWithText("Show names").performClick()
            label().assertIsDisplayed()
            compose.onNodeWithText("Older").performClick()
            label().assertDoesNotExist()
            compose.onNodeWithText("Timeline").performClick()
            compose.onNodeWithText("Manual mark", substring = true).assertExists()
            compose.onNodeWithText("Clear logs").performClick()
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(2, runBlocking { PlaybackLogs.recent(owner)!!.size })
            compose.onNodeWithText("Clear logs").performClick()
            compose.onAllNodesWithText("Clear logs").filter(hasClickAction()).onLast().performClick()
            compose.waitUntil(5000) {
                compose.onAllNodesWithText("No playback logs", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(runBlocking { PlaybackLogs.recent(owner)!!.isEmpty() })
            assertEquals(visits, MobileUsage.data.value.profile(owner).history)
        } finally {
            MobileUsage.data.value = previous
            runBlocking { PlaybackLogs.clearFor(owner) }
        }
    }
}
