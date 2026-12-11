package com.nuvio.app.features.streams

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.PlayerStreamList
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w480dp-h800dp")
class StreamFiltersUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun initialSelectionFiltersProgressiveSourcesUntilTheUserChoosesOne() {
        exercise(insidePlayer = false)
    }

    @Test fun playerSourceListResetsFiltersWhenTheEpisodeRequestChanges() {
        exercise(insidePlayer = true)
    }

    private fun exercise(insidePlayer: Boolean) {
        val dubbed1080 = stream("Dubbed 1080p", "1080")
        val dubbed720 = stream("Dubbed 720p", "720")
        val unknown = stream("Unspecified", "unknown")
        val ui = mutableStateOf(state("episode-1", dubbed1080, unknown))
        val selected = mutableListOf<StreamItem>()
        compose.setContent {
            NuvioTheme {
                Box(Modifier.fillMaxSize()) {
                    if (insidePlayer) {
                        PlayerStreamList(ui.value, onStreamSelected = { selected += it })
                    } else {
                        StreamList(
                            uiState = ui.value,
                            debridEnabled = false,
                            appendInstantServiceToDefaultName = false,
                            onStreamSelected = { stream, _, _ -> selected += stream },
                            onStreamLongPress = {},
                            resumePositionMs = null,
                            resumeProgressFraction = null,
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Audio").performClick()
        compose.onNodeWithText("Dubbed (1)").performClick()
        compose.onNodeWithText("Unspecified").assertDoesNotExist()
        compose.runOnIdle { ui.value = state("episode-1", dubbed1080, unknown, dubbed720) }
        compose.onNodeWithText("Dubbed 720p").assertIsDisplayed()
        compose.onNodeWithText("Resolution").performClick()
        compose.onNodeWithText("1080p (1)").performClick()
        compose.onNodeWithText("Dubbed 720p").assertDoesNotExist()
        compose.runOnIdle { ui.value = state("episode-1", unknown, dubbed720) }
        compose.onNodeWithText("No sources match these filters.").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(emptyList(), selected)
            ui.value = state("episode-2", unknown, dubbed720)
        }
        compose.onNodeWithText("Unspecified").assertIsDisplayed()
        compose.onNodeWithText("Dubbed 720p").performClick()
        compose.runOnIdle { assertEquals(listOf(dubbed720), selected) }
    }

    private fun stream(name: String, path: String) =
        StreamItem(name = name, url = "https://example.test/$path", addonName = "Fixture", addonId = "fixture")

    private fun state(token: String, vararg streams: StreamItem) = StreamsUiState(
        requestToken = token,
        groups = listOf(AddonStreamGroup(addonName = "Fixture", addonId = "fixture", streams = streams.toList())),
        isAnyLoading = false,
    )
}
