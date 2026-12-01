package com.nuvio.app.features.settings

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.nuvio.app.core.network.AppDns
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en-rUS-w411dp-h891dp")
class AndroidDnsSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test fun showsDefaultAndRestartPendingInTheDiagnostic() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("app_network", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        AppDns.initialize(context)
        try {
            compose.setContent { NuvioTheme { AndroidDnsSettings(isTablet = false) } }
            compose.onNodeWithText("In use: Android system DNS").assertIsDisplayed()
            compose.onNodeWithText("Test Cloudflare DNS").performTouchInput { click() }
            compose.onNodeWithText("Cloudflare DNS is off.", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Close").performClick()

            compose.onNodeWithText("Cloudflare DNS").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Force stop the app", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(preferences.getBoolean("cloudflare_doh", false))
            assertFalse(AppDns.activeCloudflare)

            compose.onNodeWithText("Test Cloudflare DNS").performClick()
            compose.onNodeWithText("Restart pending.", substring = true).assertIsDisplayed()
        } finally {
            preferences.edit().clear().commit()
            AppDns.initialize(context)
        }
    }
}
