package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TitleFilterTest {
    @Test
    fun preferencesFollowAShowButNeverAnotherProfileOrTitle() {
        val key = titleFilterKey("a", "series", "show1", "episode1")
        assertEquals(key, titleFilterKey("a", "series", "show1", "episode2"))
        assertNotEquals(key, titleFilterKey("b", "series", "show1", "episode1"))
        assertNotEquals(key, titleFilterKey("a", "series", "show2", "episode1"))
        assertFalse(key.contains("show1"))
        val selection = LocalStreamFilter("dub", "pt", "1080p", "MKV", "1–5 GiB")
        assertEquals(selection, decodeFilterPreference(selection.encodePreference()))
        assertNull(LocalStreamFilter().encodePreference())
        assertEquals(LocalStreamFilter(), decodeFilterPreference("corrupt"))
    }

    @Test
    fun sizesFormatsAndUnknownsUseOnlyAvailableMetadata() {
        fun values(file: String?, bytes: Long?) = StreamItem(
            addonName = "Local", addonId = "local",
            url = "https://unit.test/file.mp4?ignore.mkv",
            behaviorHints = StreamBehaviorHints(filename = file, videoSize = bytes),
        ).filterValues()
        val all = listOf(values("film.MKV", 1L shl 30), values("film.mp4", (1L shl 30) + 1), values(null, 0))
        val selection = LocalStreamFilter(format = "MKV", size = "≤ 1 GiB")
        assertTrue(selection.matches(all[0]))
        assertFalse(selection.matches(all[1]))
        assertEquals("1–5 GiB", all[1].size)
        assertTrue(LocalStreamFilter(size = "?", format = "?").matches(all[2]))
        assertEquals(mapOf("MKV" to 1), localStreamFilterCounts(all, selection).formats)
    }
}
