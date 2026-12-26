package com.nuvio.app.features.streams

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.PlayerStreamList
import kotlin.test.Test
import kotlin.test.assertSame
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w480dp-h800dp")
class LateSourcesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun focusSurvivesLateBatchInPlayer() = exercise(player = true, touchExploration = false)
    @Test fun touchExplorationKeepsTheFirstChoicesInTheBrowser() = exercise(player = false, touchExploration = true)

    private fun exercise(player: Boolean, touchExploration: Boolean) {
        fun group(key: String, count: Int) = AddonStreamGroup(key, key, List(count) {
            StreamItem(name = "$key $it", addonId = key, addonName = key, url = "https://fixtures.invalid/$key/$it")
        })
        val first = group("Initial", 6)
        val later = group("Later", 140)
        val ui = mutableStateOf(StreamsUiState(requestToken = "tv", groups = listOf(first), isAnyLoading = true))
        var played: StreamItem? = null
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalSourceTouchExploration provides touchExploration) {
                    if (player) PlayerStreamList(ui.value, onStreamSelected = { played = it })
                    else StreamList(
                        uiState = ui.value, debridEnabled = false, appendInstantServiceToDefaultName = false,
                        onStreamSelected = { stream, _, _ -> played = stream }, onStreamLongPress = {},
                        resumePositionMs = null, resumeProgressFraction = null,
                    )
                }
            }
        }
        val row = compose.onNodeWithText("Initial 1")
        row.assertIsDisplayed()
        if (!touchExploration) {
            row.performSemanticsAction(SemanticsActions.RequestFocus)
            row.assertIsFocused()
        }
        val fresh = first.streams[1].copy(description = "Updated details")
        val updated = first.copy(streams = first.streams.toMutableList().also { it[1] = fresh })
        compose.runOnIdle { ui.value = ui.value.copy(groups = listOf(later, updated), isAnyLoading = false) }
        row.assertIsDisplayed()
        if (!touchExploration) row.assertIsFocused()
        row.performClick()
        compose.runOnIdle { assertSame(fresh, played) }
    }
}
