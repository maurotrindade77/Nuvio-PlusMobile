package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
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
    fun aTypedPlaylistResetRecoversAheadOfFormatInspection() {
        val cause = HlsPlaylistTracker.PlaylistResetException(Uri.parse("https://example.test/live.m3u8"))
        val error = PlaybackException("playlist reset", cause, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        assertEquals(Media3LiveRecovery.Result.Reopened, Media3LiveRecovery().onFailure(player, error))
        verify(exactly = 1) { player.seekToDefaultPosition() }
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
