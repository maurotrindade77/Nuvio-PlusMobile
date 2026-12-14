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

    @Test fun detectsFrozenResumeAfterSeekWithoutReopeningOnPause() {
        val clock = MpvOpeningClock()
        assertFalse(clock.needsCompatibilityOutput(0, 0, true))
        assertFalse(clock.needsCompatibilityOutput(500, 247000, true))
        assertFalse(clock.needsCompatibilityOutput(4000, 247000, false))
        assertFalse(clock.needsCompatibilityOutput(5000, 247000, true))
        assertTrue(clock.needsCompatibilityOutput(8000, 247000, true))
        assertFalse(clock.needsCompatibilityOutput(14000, 247000, true))
    }

    @Test fun singleHalfSecondAdvanceDoesNotDisarmStallDetection() {
        val clock = MpvOpeningClock()
        assertFalse(clock.needsCompatibilityOutput(0, 0, true))
        assertFalse(clock.needsCompatibilityOutput(500, 500, true))
        assertTrue(clock.needsCompatibilityOutput(3500, 500, true))
    }

    @Test fun movingAudioWithFrozenVideoRequiresContinuousReadiness() {
        val clock = MpvOpeningClock()
        for (i in 0L..6L) {
            assertFalse(clock.needsCompatibilityOutput(i * 500, i * 500, i != 2L, 1))
        }
        assertTrue(clock.needsCompatibilityOutput(4500, 4500, true, 1))
    }
}
