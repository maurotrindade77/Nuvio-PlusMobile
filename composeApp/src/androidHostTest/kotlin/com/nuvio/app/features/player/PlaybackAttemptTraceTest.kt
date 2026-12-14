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

    @Test fun priorityFloodKeepsInitialFailureAndFinalDisposition() {
        val attempt = PlaybackAttemptTrace.Attempt("libmpv", "profile", 0, false) { 12 }
        attempt.record(PlaybackTraceEvent.ERROR, detail = "first")
        repeat(100) { attempt.record(PlaybackTraceEvent.ERROR, detail = "subsequent") }
        attempt.record(PlaybackTraceEvent.ENDED)
        val samples = attempt.summary().samples
        assertEquals("first", samples.first().detail)
        assertEquals(PlaybackTraceEvent.ENDED, samples.last().event)
        assertEquals(40, samples.size)
    }

    @Test fun subtitleNoticeAndWrongEpisodeRequireMetadataNotDialogue() {
        fun matches(obj: String) = matchesSubtitleEpisode(
            kotlinx.serialization.json.Json.parseToJsonElement(obj) as kotlinx.serialization.json.JsonObject, "tt123:1:10")
        assertTrue(matches("""{"season":1,"episode":10,"lang":"pt-BR","label":"Erro no aviso"}"""))
        assertTrue(!matches("""{"season":1,"episode":11}"""))
        assertTrue(!matches("""{"type":"notice"}"""))
        assertTrue(matches("""{"label":"SubMaker error"}"""))
    }

    @Test fun retentionStartsWhenTheAttemptFinishesAndLateEventsCannotExtendIt() {
        var now = 42L
        val attempt = PlaybackAttemptTrace.Attempt("Nuvio Engine","local",0,false) { now }
        assertTrue(!attempt.expired(900001))
        attempt.record(PlaybackTraceEvent.ERROR)
        attempt.finish()
        now += 900000
        assertTrue(!attempt.expired(now))
        attempt.record(PlaybackTraceEvent.RESUME)
        attempt.finish()
        assertTrue(attempt.expired(now+1))
        assertEquals(PlaybackTraceEvent.ERROR,attempt.summary().samples.single().event)
    }
}
