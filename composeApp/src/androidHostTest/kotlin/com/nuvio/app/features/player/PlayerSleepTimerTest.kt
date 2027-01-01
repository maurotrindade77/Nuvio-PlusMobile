package com.nuvio.app.features.player

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.core.ui.NuvioTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "pt-rBR-w800dp-h360dp")
class PlayerSleepTimerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun chooseReplaceAndTurnOffTimerOnSmallLandscapeScreen() {
        var current by mutableStateOf<PlayerSleepTimer?>(null)
        var chosen = 0
        compose.setContent {
            NuvioTheme {
                SleepTimerDialog(
                    timer = current, isEpisode = true, onDismiss = {},
                    onMinutes = {
                        chosen = it
                        current = PlayerSleepTimer.Countdown(TimeSource.Monotonic.markNow() + it.minutes)
                    },
                    onEnd = { current = PlayerSleepTimer.AtEnd(SleepEpisode("show", 1, 1)) },
                    onCancel = { current = null },
                )
            }
        }
        for (minutes in listOf(15, 30, 45, 60, 90)) {
            compose.onNodeWithText("$minutes min").performScrollTo().assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(minutes, chosen) }
        }
        compose.onNodeWithText("Pausa em ", substring = true).assertExists()
        compose.onNodeWithText("Parar ao fim deste episódio").performScrollTo().performClick()
        compose.onNodeWithText("O próximo episódio", substring = true).assertExists()
        compose.onNodeWithText("Desativar temporizador").performScrollTo().performClick()
        compose.runOnIdle { assertNull(current) }
    }

    @Test fun movieHasNoEpisodeAction() {
        compose.setContent {
            NuvioTheme { SleepTimerDialog(null, false, {}, {}, {}, {}) }
        }
        compose.onNodeWithText("15 min").assertExists()
        compose.onNodeWithText("Parar ao fim deste episódio").assertDoesNotExist()
        compose.onNodeWithText("Desativar temporizador").assertDoesNotExist()
    }
}
