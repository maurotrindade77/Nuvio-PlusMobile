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

    @Test
    fun countsApplyTheOtherFiltersAndIncludeUnknownSources() {
        fun stream(label: String, sub: String? = null) = StreamItem(
            title = label,
            addonName = "Fixture",
            addonId = "fixture",
            externalSubtitles = listOfNotNull(sub?.let { StreamSubtitle("https://example.com/sub.vtt", it) }),
        )
        val values = listOf(stream("A Dublado 1080p", "pt"), stream("B Dublado 720p", "pt"),
            stream("C 1080p", "en"), stream("D")).map(StreamItem::filterValues)
        val dubbed1080 = LocalStreamFilter(audio = "dub", resolution = "1080p")
        val counts = localStreamFilterCounts(values, dubbed1080)
        assertEquals(mapOf("dub" to 1, "?" to 1), counts.audio)
        assertEquals(mapOf("1080p" to 1, "720p" to 1), counts.resolutions)
        assertEquals(mapOf("pt" to 1), counts.subtitles)
        assertEquals(1, values.count(dubbed1080::matches))
        assertEquals(4, values.count(LocalStreamFilter()::matches))
    }

    @Test
    fun filenameAndAudioMarkersIgnoreUrlsNegationsAndSubtitleLabels() {
        val stream = StreamItem(
            title = "Áudio: PT-BR | Legendas: EN-US | Não dublado https://example.test/4k/english",
            addonName = "Fixture", addonId = "fixture",
            behaviorHints = StreamBehaviorHints(filename = "episode.1920x1080.mkv"),
        )
        assertEquals(setOf("pt"), stream.filterValues().audio)
        assertEquals("1080p", stream.filterValues().resolution)
        assertEquals("?", stream.copy(description = "720p").filterValues().resolution)
    }
}
