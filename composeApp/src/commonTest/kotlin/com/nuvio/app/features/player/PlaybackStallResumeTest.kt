package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackStallResumeTest {

    @Test
    fun closedStreamAfterPlaybackKeepsTheStalledPositionForTheNextPrepare() {
        val initialPositionMs = 1_193_023L
        val stalledPositionMs = 1_245_041L
        val session = PlaybackReopenSession(initialPositionMs)

        assertEquals(initialPositionMs, session.prepareStartPositionMs())
        session.onReady()

        val reopened = session.onFailure(
            failure = PlaybackSourceFailure.ClosedStream,
            positionMs = stalledPositionMs,
            durationMs = 2_721_803L,
        )

        assertTrue(reopened)
        assertEquals(stalledPositionMs, session.prepareStartPositionMs())
        assertTrue(session.probeAttempted)

        val adoptedRewoundPosition = session.onFailure(
            failure = PlaybackSourceFailure.ReadPositionOutOfRange,
            positionMs = initialPositionMs,
            durationMs = 2_721_803L,
        )

        assertFalse(adoptedRewoundPosition)
        assertEquals(stalledPositionMs, session.prepareStartPositionMs())
        assertFalse(
            useVodCacheForSource(
                vodCacheEnabled = true,
                youtubeChunked = false,
                adaptive = false,
                loopback = true,
            ),
        )
    }

    @Test
    fun startupFailureDoesNotReplaceTheInitialPosition() {
        val session = PlaybackReopenSession(initialPositionMs = 1_193_023L)

        val reopened = session.onFailure(
            failure = PlaybackSourceFailure.ClosedStream,
            positionMs = 0L,
            durationMs = 0L,
        )

        assertFalse(reopened)
        assertEquals(1_193_023L, session.prepareStartPositionMs())
        assertFalse(session.probeAttempted)
    }

    @Test
    fun silentVodStallReopensOnceAtLatestPositionAndSharesTheErrorBudget() {
        val session = PlaybackReopenSession(null)
        fun sample(now: Long, position: Long, buffer: Long, playing: Boolean, eligible: Boolean = true) =
            session.onProgressSample(now, position, buffer, 120_000, playing, eligible)

        assertFalse(sample(0, 0, 0, playing = false))
        assertFalse(sample(30_000, 0, 0, playing = false))
        assertFalse(sample(31_000, 2_000, 8_000, playing = true))
        assertFalse(sample(32_000, 3_000, 8_000, playing = true))
        assertFalse(sample(49_000, 3_000, 9_000, playing = false))
        assertFalse(sample(68_999, 3_000, 9_000, playing = false))
        assertTrue(sample(69_000, 3_000, 9_000, playing = false))
        assertEquals(3_000L, session.prepareStartPositionMs())
        assertFalse(session.onFailure(PlaybackSourceFailure.ClosedStream, 3_000, 120_000))
        assertFalse(sample(69_001, 3_000, 9_000, playing = false))
        assertFalse(sample(100_000, 3_000, 9_000, playing = false))
    }

    @Test
    fun pauseSeekAndThrottlingDiscardElapsedStallTime() {
        val session = PlaybackReopenSession(null)
        fun sample(now: Long, position: Long, playing: Boolean, eligible: Boolean = true) =
            session.onProgressSample(now, position, 60_000, 120_000, playing, eligible)

        assertFalse(sample(0, 2_000, playing = true))
        assertFalse(sample(1_000, 3_000, playing = true))
        assertFalse(sample(20_000, 3_000, playing = false, eligible = false))
        assertFalse(sample(41_000, 3_000, playing = false))
        session.onSeek()
        assertFalse(sample(65_000, 56_000, playing = false))
        assertFalse(sample(84_999, 56_000, playing = false))
        assertTrue(sample(85_000, 56_000, playing = false))
        assertEquals(56_000L, session.prepareStartPositionMs())
    }
}
