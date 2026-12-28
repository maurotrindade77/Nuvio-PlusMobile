package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FractionResumeHoldTest {
    @Test
    fun mpvReceivesOneAbsoluteOrRelativeStart() {
        assertEquals("start=+60.123", mpvResumeOption(60_123L, 0.75f))
        assertEquals("start=37.5000%", mpvResumeOption(0L, 0.375f))
        assertNull(mpvResumeOption(0L, Float.NaN))
        assertNull(mpvResumeOption(0L, 1f))
        assertNull(mpvResumeOption(0L, null))
    }

    @Test
    fun `fraction starts only when there is no start position`() {
        assertEquals(0.4f, 0.4f.resumeStartFraction(0L))
        assertNull(0.4f.resumeStartFraction(120_000L))
    }

    @Test
    fun `fraction outside the title is ignored`() {
        assertNull(null.resumeStartFraction(0L))
        assertNull(0f.resumeStartFraction(0L))
        assertNull(1f.resumeStartFraction(0L))
    }

    @Test
    fun `snapshot stays loading while the hold is active`() {
        val ready = PlayerPlaybackSnapshot(isLoading = false, isPlaying = true)
        val hold = FractionResumeHold(0.4f)

        assertTrue(ready.withFractionResumeHold(hold).isLoading)

        hold.fraction = null
        assertFalse(ready.withFractionResumeHold(hold).isLoading)
    }
}
