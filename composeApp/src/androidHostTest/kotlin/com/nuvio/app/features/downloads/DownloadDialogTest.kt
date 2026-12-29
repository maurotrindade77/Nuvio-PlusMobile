package com.nuvio.app.features.downloads

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nuvio.app.features.streams.OfflineDownloadDialog
import com.nuvio.app.features.streams.StreamItem
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "pt-rBR-w360dp-h800dp")
class DownloadDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun oldErrorAndRetryBelongToTheOriginalSourceOnly() {
        val context = RuntimeEnvironment.getApplication()
        DownloadsStorage.initialize(context)
        DownloadsPlatformDownloader.scheduler(context)
        val repo = DownloadsRepository
        val failed = downloadItem("https://example.invalid/episode?key=old").copy(
            contentType = "series", seasonNumber = 2, episodeNumber = 1, status = DownloadStatus.Failed,
            errorMessage = "HTTP 302", sourceHeaders = emptyMap(), providerAddonId = "first",
        )
        repo.clearLocalState()
        DownloadsStorage.savePayload(Json.encodeToString(mapOf("items" to listOf(failed))))
        repo.ensureLoaded()
        val choice = mutableStateOf(StreamItem(url = failed.sourceUrl, addonId = "first", addonName = "First"))
        var confirmedId: String? = null
        try {
            compose.setContent {
                OfflineDownloadDialog(choice.value, "Test", failed.parentMetaId, 2, 1, dismiss = {}) {
                    _, _, consent, id ->
                    assertFalse(consent)
                    confirmedId = id
                }
            }
            compose.onNodeWithText("HTTP 302").assertIsDisplayed()
            compose.runOnIdle {
                choice.value = StreamItem(url = "https://other.invalid/media", addonId = "second", addonName = "Second")
            }
            compose.onNodeWithText("HTTP 302").assertDoesNotExist()
            compose.onNodeWithText("Apenas em redes sem franquia", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Os downloads também podem usar dados móveis.").assertExists()
            compose.onNodeWithText("Trocar fonte").assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(failed.id, confirmedId) }
        } finally {
            repo.clearLocalState()
        }
    }
}
