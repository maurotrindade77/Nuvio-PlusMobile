package com.nuvio.app.features.player

import com.nuvio.app.features.profiles.ProfileRepository
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LivePlaybackTraceTest {
    @Test
    fun oneSessionRecordsBufferingAndFramesAcrossTwoAttempts() {
        val channel = LivePlaybackChannel(ProfileRepository.activeProfileId)
        val first = LivePlaybackTrace.Handle(channel)
        try {
            first.snapshot(true, 1_000, 3_000, true, true, false, false, 10)
            first.event(LiveTraceEvent.FirstFrame)
            LivePlaybackTrace.userAction(LiveTraceEvent.ReloadSources)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            first.snapshot(true, 2_000, 0, false, true, true, false, 11)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
            first.snapshot(true, 2_000, 2_000, true, true, false, false, 13)
            first.event(LiveTraceEvent.Recovery)
            first.detach()

            val second = LivePlaybackTrace.Handle(channel)
            second.prepare()
            second.snapshot(true, 3_000, 4_000, true, true, false, false, 1)
            second.event(LiveTraceEvent.AudioAdvance)
            first.event(LiveTraceEvent.Error)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
            second.snapshot(true, 33_000, 5_000, true, true, false, false, 720)
            LivePlaybackTrace.finish(channel)

            val report = assertNotNull(LivePlaybackTrace.latest())
            assertEquals(2, report.attempts)
            assertEquals(listOf(1, 2), report.samples.map { it.attempt }.distinct())
            assertEquals(719, report.samples.last().videoFramesDelta)
            assertEquals(30_000L, report.samples.last().sinceAudioAdvanceMs)
            assertEquals(5_000L, report.samples.last().bufferedAheadMs)
            assertEquals(2_000L, report.incidents.single { it.kind == LiveTraceEvent.Rebuffer }.durationMs)
            assertTrue(report.incidents.any { it.kind == LiveTraceEvent.ReloadSources })
            assertTrue(report.incidents.any { it.kind == LiveTraceEvent.Recovery })
            assertTrue(report.incidents.none { it.kind == LiveTraceEvent.Error })
        } finally {
            LivePlaybackTrace.finish(channel)
        }
    }

    @Test
    fun aLongSessionBoundsSamplesAndIncidentsAndCannotRestartFromLateCallbacks() {
        val channel = LivePlaybackChannel(ProfileRepository.activeProfileId)
        val handle = LivePlaybackTrace.Handle(channel)
        try {
            repeat(150) { i ->
                ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
                handle.snapshot(true, i * 30_000L, 500, true, true, false, false, null)
                handle.event(LiveTraceEvent.Tracks)
            }
            handle.snapshot(true, 4_500_000, 0, false, false, true, false, null)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
            LivePlaybackTrace.finish(channel)
            val closed = assertNotNull(LivePlaybackTrace.latest())
            assertEquals(128, closed.incidents.size)
            assertEquals(96, closed.samples.size)
            assertTrue(closed.samples.all { it.videoFrames == null && it.sinceAudioAdvanceMs == null })
            assertEquals(3_000L, closed.incidents.single { it.kind == LiveTraceEvent.Pause }.durationMs)
            assertTrue(closed.incidents.none { it.kind == LiveTraceEvent.Rebuffer })
            handle.snapshot(true, 0, 0, false, true, true, false, 0)
            assertEquals(closed, LivePlaybackTrace.latest())
        } finally {
            LivePlaybackTrace.finish(channel)
        }
    }

    @Test fun clearInvalidatesOldHandlesAndKeepsOtherKeys() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        LivePlaybackTrace.initialize(context)
        val prefs = context.getSharedPreferences("live_playback_diagnostics", 0)
        prefs.edit().putString("other", "retained").commit()
        val channel = LivePlaybackChannel(ProfileRepository.activeProfileId)
        val stale = LivePlaybackTrace.Handle(channel)
        stale.snapshot(true, 1000, 3000, true, true, false, false, 10)
        assertTrue(!LivePlaybackTrace.clearFor("wrong-profile"))
        assertNotNull(LivePlaybackTrace.latest())
        assertTrue(LivePlaybackTrace.clearFor(LivePlaybackTrace.profileToken()))
        stale.snapshot(true, 2000, 3000, true, true, false, false, 20)
        kotlin.test.assertNull(LivePlaybackTrace.latest())
        assertEquals("retained", prefs.getString("other", null))
        val fresh = LivePlaybackTrace.Handle(channel)
        fresh.snapshot(true, 3000, 3000, true, true, false, false, 30)
        assertNotNull(LivePlaybackTrace.latest())
        LivePlaybackTrace.finish(channel)
    }
}
