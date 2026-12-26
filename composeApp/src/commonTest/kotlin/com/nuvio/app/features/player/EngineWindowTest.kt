package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EngineWindowTest {
    private val source = PlaybackKey("playlist.m3u8", "episode", 1, 2)

    @Test fun confirmedLiveSurvivesBothSwitchesButNeverChangesAnotherSource() {
        val window = EngineWindow()
        assertEquals(19_868L, window.startPosition(source, "series", 19_868L))
        window.observeLive(source)
        assertEquals(0L, window.startPosition(source, "series", 16_800L))
        window.retainOnly(source)
        assertEquals(0L, window.startPosition(source, "series", 19_868L))
        val next = source.copy(episodeNumber = 3)
        assertEquals(91_000L, window.startPosition(next, "series", 91_000L))
        assertEquals(10L, window.startPosition(source.copy(sourceRevision = 1), "series", 10L))
        window.retainOnly(next)
        assertNull(window.startPosition(source, "series", null))
        assertEquals(0L, window.startPosition(next, "live-tv:channel", 7000L))
    }

    @Test fun slidingWindowUsesPeriodTimeAndAnUnchangedMediaClockDoesNotAdvance() {
        val before = PlayerPlaybackSnapshot(positionMs = 16_000L, isLive = true, liveWindowOffsetMs = 2000L)
        assertEquals(3200L, before.copy(positionMs = 15_200L, liveWindowOffsetMs = 6000L).progressSince(before))
        assertEquals(0L, before.copy(positionMs = 12_000L, liveWindowOffsetMs = 6000L).progressSince(before))
        assertEquals(0L, before.copy(liveWindowOffsetMs = null).progressSince(before))
        assertEquals(250L, before.copy(positionMs = 16_250L, isLive = false).progressSince(before))
    }
}
