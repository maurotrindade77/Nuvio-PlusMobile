package com.nuvio.app.features.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker
import com.nuvio.app.core.auth.findCause

/** Owned by the source session, even when the engine instance is rebuilt. */
@OptIn(UnstableApi::class)
internal class Media3LiveRecovery {
    enum class Result { NotApplicable, Reopened, Exhausted }

    private val windowBudget = PlaybackRepairBudget(limit = 1)
    private val watchdog = LiveProgressWatchdog()
    private val window = Timeline.Window()
    private var confirmedLive = false
    private var lastLivePosition = 0L
    private var lastLiveDuration = 0L

    fun observe(player: Player) {
        if (player.isCurrentMediaItemLive && player.isCurrentMediaItemDynamic && player.playbackState == Player.STATE_READY) {
            confirmedLive = true
            lastLivePosition = player.currentPosition.coerceAtLeast(0L)
            lastLiveDuration = player.duration.coerceAtLeast(0L)
        }
        val inLiveWindow = player.isCurrentMediaItemLive && player.isCurrentMediaItemDynamic
        if (inLiveWindow) windowBudget.observe(positionOnTimeline(player), player.isPlaying)
    }

    /** Never credit the short substitute as watched content or let it rearm recovery. */
    fun snapshot(player: Player, raw: PlayerPlaybackSnapshot, vod: VodPlaybackContinuity): PlayerPlaybackSnapshot {
        observe(player)
        if (!isShortReplacement(player)) return vod.observe(raw)
        return raw.copy(
            isEnded = false,
            isLive = true,
            positionMs = lastLivePosition,
            durationMs = lastLiveDuration,
            bufferedPositionMs = lastLivePosition,
            liveInterrupted = endedAfterShortReplacement(player),
        )
    }

    fun onSeek() {
        windowBudget.resetProgress()
        watchdog.resetTiming()
    }

    fun resetWatchdog() = watchdog.resetTiming()

    fun monitor(player: Player, now: Long, eligible: Boolean): Boolean {
        val hls = (player as? ExoPlayer)?.takeIf { eligible && it.currentManifest is HlsManifest && !it.isTunnelingEnabled }
        return watchdog.shouldRecover(
            now, positionOnTimeline(player), player.isPlaying,
            eligible && player.isCurrentMediaItemLive && player.isCurrentMediaItemDynamic,
            videoFrames = hls?.videoDecoderCounters?.run { ensureUpdated(); renderedOutputBufferCount },
            audioBuffers = hls?.audioDecoderCounters?.run { ensureUpdated(); renderedOutputBufferCount },
        ) && reopenWindow(player)
    }

    fun positionOnTimeline(player: Player): Long {
        val timeline = player.currentTimeline
        val index = player.currentMediaItemIndex
        val started = if (index in 0 until timeline.windowCount) timeline.getWindow(index, window).windowStartTimeMs else C.TIME_UNSET
        val origin = when {
            started != C.TIME_UNSET -> started
            index in 0 until timeline.windowCount -> window.positionInFirstPeriodMs
            else -> 0L
        }
        return origin + player.currentPosition
    }

    private fun reopenWindow(player: Player): Boolean {
        watchdog.resetTiming()
        if (!windowBudget.tryBegin()) return false
        player.seekToDefaultPosition()
        player.prepare()
        return true
    }

    fun reconnect(player: Player): Boolean = confirmedLive && reopenWindow(player)

    fun onFailure(player: Player, error: PlaybackException, segmentMissing: Boolean = false): Result {
        val live = player.isCurrentMediaItemLive && player.isCurrentMediaItemDynamic
        val windowFailure = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
            error.findCause<HlsPlaylistTracker.PlaylistResetException>() != null || segmentMissing
        if (!live || !windowFailure) return Result.NotApplicable
        return if (reopenWindow(player)) Result.Reopened else Result.Exhausted
    }

    /**
     * Only an established moving live timeline that becomes a short, finite non-live
     * timeline is eligible. An ended finite live event or an unclassified source is not.
     */
    fun endedAfterShortReplacement(player: Player): Boolean =
        isShortReplacement(player) && player.playbackState == Player.STATE_ENDED

    private fun isShortReplacement(player: Player): Boolean =
        confirmedLive &&
            !player.isCurrentMediaItemLive && !player.isCurrentMediaItemDynamic &&
            player.duration != C.TIME_UNSET && player.duration in 1..30_000L
}
