package com.nuvio.app.features.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Media3LiveRecoveryTest {
    private val player = mockk<Player>(relaxed = true)
    private var live = true
    private var dynamic = true
    private var position = 0L
    private var duration = 24_000L
    private var state = Player.STATE_READY
    private var playing = true

    init {
        every { player.isCurrentMediaItemLive } answers { live }
        every { player.isCurrentMediaItemDynamic } answers { dynamic }
        every { player.currentPosition } answers { position }
        every { player.duration } answers { duration }
        every { player.playbackState } answers { state }
        every { player.isPlaying } answers { playing }
    }

    @Test
    fun liveWindowSeeksAndPreparesTheSamePausedPlayerOncePerIncident() {
        val policy = Media3LiveRecovery()
        val error = PlaybackException("window moved", null, PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW)
        playing = false
        assertEquals(Media3LiveRecovery.Result.Reopened, policy.onFailure(player, error))
        policy.observe(player)
        assertEquals(Media3LiveRecovery.Result.Exhausted, policy.onFailure(player, error))
        verify(exactly = 1) { player.seekToDefaultPosition() }
        verify(exactly = 1) { player.prepare() }
        verify(exactly = 0) { player.playWhenReady = any() }

        playing = true
        repeat(16) {
            position = it * 1_000L
            policy.observe(player)
        }
        assertEquals(Media3LiveRecovery.Result.Reopened, policy.onFailure(player, error))
        verify(exactly = 2) { player.prepare() }
    }

    @Test
    fun aLiveSegment404RecoversLocallyWhileTheSameErrorInVodDoesNot() {
        val policy = Media3LiveRecovery()
        val error = PlaybackException("HTTP 404", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        assertEquals(Media3LiveRecovery.Result.NotApplicable, policy.onFailure(player, error))
        assertEquals(Media3LiveRecovery.Result.Reopened, policy.onFailure(player, error, segmentMissing = true))
        live = false
        dynamic = false
        assertEquals(Media3LiveRecovery.Result.NotApplicable, policy.onFailure(player, error, segmentMissing = true))
    }

    @Test
    fun onlyAnEstablishedLiveTimelineThatBecomesAShortVodSuppressesTheEnd() {
        val policy = Media3LiveRecovery()
        policy.observe(player)
        state = Player.STATE_ENDED
        dynamic = false
        assertFalse(policy.endedAfterShortReplacement(player))
        live = false
        assertTrue(policy.endedAfterShortReplacement(player))
        assertFalse(Media3LiveRecovery().endedAfterShortReplacement(player))
        duration = 31_000L
        assertFalse(policy.endedAfterShortReplacement(player))
    }
}
