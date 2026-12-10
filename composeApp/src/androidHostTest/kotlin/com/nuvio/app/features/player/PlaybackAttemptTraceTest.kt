package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaybackAttemptTraceTest {
    @Test
    fun repeatedEventsAreBoundedAndStoppedAttemptsIgnoreLateCallbacks() {
        var now = 10L
        val attempt = PlaybackAttemptTrace.Attempt("Media3", "profile", now, true) { now }
        repeat(50) {
            now++
            attempt.record(PlaybackTraceEvent.DNS)
            attempt.record(PlaybackTraceEvent.BUFFERING)
        }
        attempt.finish()
        now += 100
        attempt.record(PlaybackTraceEvent.RESUME)
        val summary = attempt.summary()
        assertEquals(50L, summary.duration)
        assertEquals(40, summary.samples.size)
        assertEquals(1, summary.samples.count { it.event == PlaybackTraceEvent.DNS })
        assertTrue(summary.samples.none { it.event == PlaybackTraceEvent.RESUME })
    }
}
