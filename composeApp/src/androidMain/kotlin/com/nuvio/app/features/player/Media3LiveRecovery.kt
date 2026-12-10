package com.nuvio.app.features.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker
import com.nuvio.app.core.auth.findCause

/** Owned by the source session, even when the engine instance is rebuilt. */
@OptIn(UnstableApi::class)
internal class Media3LiveRecovery {
    enum class Result { NotApplicable, Reopened, Exhausted }

    private val windowBudget = PlaybackRepairBudget(limit = 1)
    private var confirmedLive = false

    fun observe(player: Player) {
        if (player.isCurrentMediaItemLive && player.isCurrentMediaItemDynamic && player.playbackState == Player.STATE_READY) {
            confirmedLive = true
        }
        val inLiveWindow = player.isCurrentMediaItemLive && player.isCurrentMediaItemDynamic
        windowBudget.observe(player.currentPosition, inLiveWindow && player.isPlaying)
    }

    fun onSeek() {
        windowBudget.resetProgress()
    }

    fun onFailure(player: Player, error: PlaybackException, segmentMissing: Boolean = false): Result {
        val live = player.isCurrentMediaItemLive && player.isCurrentMediaItemDynamic
        val windowFailure = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
            error.findCause<HlsPlaylistTracker.PlaylistResetException>() != null || segmentMissing
        if (!live || !windowFailure) return Result.NotApplicable
        if (!windowBudget.tryBegin()) return Result.Exhausted
        player.seekToDefaultPosition()
        player.prepare()
        return Result.Reopened
    }

    /**
     * Only an established moving live timeline that becomes a short, finite non-live
     * timeline is eligible. An ended finite live event or an unclassified source is not.
     */
    fun endedAfterShortReplacement(player: Player): Boolean =
        confirmedLive && player.playbackState == Player.STATE_ENDED &&
            !player.isCurrentMediaItemLive && !player.isCurrentMediaItemDynamic &&
            player.duration != C.TIME_UNSET && player.duration in 1..30_000L
}
