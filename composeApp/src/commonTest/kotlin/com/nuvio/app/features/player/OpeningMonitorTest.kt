package com.nuvio.app.features.player

import com.nuvio.app.features.player.OpeningMonitor.Action
import kotlin.test.Test
import kotlin.test.assertEquals

class OpeningMonitorTest {
    private fun OpeningMonitor.tick(tick: Int, ready: Boolean = true, pos: Long = 0, frame: Boolean = false) =
        sample(tick * 500L, ready, frame, pos, 1000, 0, 0)

    @Test fun readyWithoutOutputReopensOnceThenAllowsManualRecovery() {
        val watch = OpeningMonitor(15)
        for (i in 0..23) assertEquals(Action.Wait, watch.tick(i))
        assertEquals(Action.Reopen, watch.tick(24))
        for (i in 25..48) assertEquals(Action.Wait, watch.tick(i))
        assertEquals(Action.Ask, watch.tick(49))
        watch.tick(50, pos = 150, frame = true)
        assertEquals(Action.Confirmed, watch.tick(51, pos = 300, frame = true))
    }

    @Test fun bufferingHonorsTimeoutAndPausesBeforeAllowingFallback() {
        val watch = OpeningMonitor(18)
        for (i in 0..24) assertEquals(Action.Wait, watch.tick(i, ready = false))
        watch.interrupt()
        for (i in 40..75) assertEquals(Action.Wait, watch.tick(i, ready = false))
        assertEquals(Action.Reopen, watch.tick(76, ready = false))
        for (i in 77..112) assertEquals(Action.Wait, watch.tick(i, ready = false))
        assertEquals(Action.Fallback, watch.tick(113, ready = false))
    }

    @Test fun seeksAndLongGapsCannotConfirmAStart() {
        val watch = OpeningMonitor(12)
        watch.tick(0)
        watch.tick(1, pos = 80_000, frame = true)
        assertEquals(Action.Wait, watch.tick(2, pos = 80_200, frame = true))
        assertEquals(Action.Wait, watch.tick(10, pos = 80_400, frame = true))
        assertEquals(Action.Wait, watch.tick(11, pos = 80_600, frame = true))
        assertEquals(Action.Confirmed, watch.tick(12, pos = 80_800, frame = true))
    }

    @Test fun movingAudioDoesNotReopenBehindTheUser() {
        val watch = OpeningMonitor(12)
        repeat(48) { assertEquals(Action.Wait, watch.sample(500L*it, true, false, 0, 0, it, 0)) }
        assertEquals(Action.Ask, watch.sample(24000L, true, false, 0, 0, 48, 0))
    }
}
