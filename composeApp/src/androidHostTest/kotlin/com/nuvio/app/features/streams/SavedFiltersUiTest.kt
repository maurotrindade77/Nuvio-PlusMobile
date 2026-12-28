package com.nuvio.app.features.streams

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import com.nuvio.app.MobileUsage
import com.nuvio.app.mobilePlayback
import com.nuvio.app.playbackOwner
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SavedFiltersUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun returningToAnEpisodeReadsTheSavedFilterAndClearRemovesIt() {
        val original = mobilePlayback
        MobileUsage.initialize(RuntimeEnvironment.getApplication())
        val owner = playbackOwner()
        val originalKey = titleFilterKey(owner, "series", "show", "episode1")
        val otherKey = titleFilterKey(owner, "series", "other", "episode1")
        val state = mutableStateOf(StreamsUiState(requestToken = "episode1", filterKey = originalKey))
        val saved = LocalStreamFilter(audio = "dub", format = "MKV")
        lateinit var active: Pair<LocalStreamFilter, (LocalStreamFilter) -> Unit>
        try {
            compose.setContent { active = rememberLocalStreamFilter(state.value) }
            compose.runOnIdle { active.second(saved) }
            compose.runOnIdle {
                assertEquals(saved, decodeFilterPreference(MobileUsage.readTitleFilter(originalKey)))
                state.value = StreamsUiState(requestToken = "other", filterKey = otherKey)
            }
            compose.runOnIdle {
                assertEquals(LocalStreamFilter(), active.first)
                state.value = StreamsUiState(requestToken = "episode2", filterKey = originalKey)
            }
            compose.runOnIdle {
                assertEquals(saved, active.first)
                active.second(LocalStreamFilter())
                assertNull(MobileUsage.readTitleFilter(originalKey))
            }
        } finally {
            mobilePlayback = original
        }
    }
}
