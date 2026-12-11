package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackContinuityTest {
    @Test
    fun substituteClipDoesNotReplacePositionOrCompleteVod() {
        val vod = VodPlaybackContinuity()
        val movie = PlayerPlaybackSnapshot(isPlaying = true, positionMs = 110_000, durationMs = 600_000)
        vod.observe(movie)
        vod.observe(movie.copy(positionMs = 110_750))

        val substitute = PlayerPlaybackSnapshot(isEnded = true, positionMs = 9_000, durationMs = 9_000)
        val result = vod.observe(substitute)
        assertEquals(110_750L, result.positionMs)
        assertEquals(movie.durationMs, result.durationMs)
        assertTrue(result.vodInterrupted)
        assertFalse(result.isEnded)
        assertEquals(substitute, VodPlaybackContinuity().observe(substitute))
        val naturalEnd = movie.copy(isPlaying = false, isEnded = true, positionMs = movie.durationMs)
        assertEquals(naturalEnd, vod.observe(naturalEnd))
    }

    @Test
    fun liveWatchdogRequiresRenderingAndRestartsTimingAfterPauseAndProgress() {
        val watchdog = LiveProgressWatchdog()
        assertFalse(watchdog.shouldRecover(0, 500, rendering = false, eligible = true))
        assertFalse(watchdog.shouldRecover(30_000, 500, rendering = false, eligible = true))
        assertFalse(watchdog.shouldRecover(30_001, 500, rendering = true, eligible = true))
        assertFalse(watchdog.shouldRecover(31_001, 1_500, rendering = true, eligible = true))
        assertFalse(watchdog.shouldRecover(51_001, 25_000, rendering = false, eligible = false))
        assertFalse(watchdog.shouldRecover(71_001, 50_000, rendering = true, eligible = true))
        assertFalse(watchdog.shouldRecover(72_001, 51_000, rendering = true, eligible = true))
        assertFalse(watchdog.shouldRecover(91_999, 51_000, rendering = false, eligible = true))
        assertTrue(watchdog.shouldRecover(92_001, 51_000, rendering = false, eligible = true))
    }
}
