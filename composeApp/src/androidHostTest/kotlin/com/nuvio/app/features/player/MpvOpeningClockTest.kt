package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MpvOpeningClockTest {
    @Test fun frozenFirstFrameRetriesOnlyOnceAndOnlyAfterContinuousReadiness() {
        val clock = MpvOpeningClock()
        assertFalse(clock.needsCompatibilityOutput(0, 41, true))
        assertFalse(clock.needsCompatibilityOutput(3000, 41, false))
        assertFalse(clock.needsCompatibilityOutput(7000, 41, true))
        assertFalse(clock.needsCompatibilityOutput(9999, 41, true))
        assertTrue(clock.needsCompatibilityOutput(10000, 41, true))
        assertFalse(clock.needsCompatibilityOutput(18000, 41, true))
    }

    @Test fun advancingOrSeekingBackFromPlaybackDoesNotTriggerOpeningRepair() {
        val clock = MpvOpeningClock()
        for ((index, time) in listOf(0L, 41L, 83L, 550L, 41L, 41L).withIndex()) {
            assertFalse(clock.needsCompatibilityOutput(index * 4000L, time, true))
        }
    }
}
