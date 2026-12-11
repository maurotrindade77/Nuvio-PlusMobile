package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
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
    fun localEndpointsDoNotDependOnPublicNetworkValidation() {
        for (host in listOf("192.168.0.2", "10.2.3.4", "172.31.255.7", "[fd00::2]", "nas.local", "localhost")) {
            assertTrue(isLanPlaybackSource("http://$host/media"))
        }
        for (host in listOf("192.169.0.2", "172.32.0.1", "localhost.invalid", "example.com")) {
            assertFalse(isLanPlaybackSource("https://$host/media"))
        }
    }

    @Test
    fun movingWindowCountsAsProgressOnlyWhenRenderingAndRearmsARecovery() {
        val recovery = Media3LiveRecovery()
        val timeline = mockk<Timeline>()
        var start = 100_000L
        every { player.currentTimeline } returns timeline
        every { player.currentMediaItemIndex } returns 0
        every { timeline.windowCount } returns 1
        every { timeline.getWindow(0, any()) } answers {
            secondArg<Timeline.Window>().also { it.windowStartTimeMs = start }
        }
        position = 500L
        recovery.observe(player)
        assertTrue(recovery.reconnect(player))
        playing = false
        repeat(18) { start += 1_000L; recovery.observe(player) }
        assertFalse(recovery.reconnect(player))
        playing = true
        repeat(18) { start += 1_000L; recovery.observe(player) }
        assertTrue(recovery.reconnect(player))
        verify(exactly = 2) { player.prepare() }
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
