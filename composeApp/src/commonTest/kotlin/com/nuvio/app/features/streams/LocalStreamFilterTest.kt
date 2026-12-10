package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalStreamFilterTest {
    @Test
    fun matchesCombinedAudioLabelSubtitleLanguageAndResolution() {
        val stream = StreamItem(
            title = "Feature 4K Dublado", addonName = "Example", addonId = "example",
            externalSubtitles = listOf(StreamSubtitle("https://example.com/sub.vtt", "eng")),
        )
        val values = stream.filterValues()
        assertEquals("2160p", values.resolution)
        assertTrue(LocalStreamFilter("dub", "eng", "2160p").matches(values))
        assertFalse(LocalStreamFilter("eng").matches(values))
        assertFalse(LocalStreamFilter(resolution = "1080p").matches(values))
        assertTrue(LocalStreamFilter().matches(values))
    }
}
