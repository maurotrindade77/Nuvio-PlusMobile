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

    @Test fun resolutionPairsWithItsOwnStartAndFailureSurvivesSaturation() {
        var now = 0L
        val attempt = PlaybackAttemptTrace.Attempt("Media3", "profile", 0, true) { now }
        val client = okhttp3.OkHttpClient()
        fun call() = client.newCall(okhttp3.Request.Builder().url("https://example.org/secret.ts?token=private").build())
        val a = call()
        val b = call()
        val listenerA = attempt.listener()
        val listenerB = attempt.listener()
        listenerA.dnsStart(a, "example.org")
        now = 5
        listenerB.dnsStart(b, "example.org")
        now = 8
        listenerB.dnsEnd(b, "example.org", listOf(java.net.InetAddress.getLoopbackAddress()))
        val sample = attempt.summary().samples.last()
        assertEquals(3L, sample.elapsedMs)
        assertEquals(8L, sample.ms)
        repeat(50) { attempt.record(PlaybackTraceEvent.BUFFERING) }
        now = 60
        listenerA.callFailed(a, java.net.UnknownHostException("example.org"))
        attempt.record(PlaybackTraceEvent.ERROR)
        attempt.record(PlaybackTraceEvent.RECOVERY)
        val events = attempt.summary().samples
        assertEquals(40, events.size)
        assertEquals(60L, events.single { it.event == PlaybackTraceEvent.DNS_FAILURE }.elapsedMs)
        assertEquals(PlaybackTraceEvent.RECOVERY, events.last().event)
        assertTrue(listOf("example.org", "secret", "private").none { it in events.toString() })
    }
}
