package com.nuvio.app.features.player

internal enum class PlaybackSourceFailure {
    None,
    ClosedStream,
    ReadPositionOutOfRange,
    ConnectionInterrupted,
}

/**
 * Remembers where a source that already started playing should be reopened.
 * The prepare position is the value written to the player as startPositionMs.
 */
internal class PlaybackReopenSession(
    private val initialPositionMs: Long?,
) {
    var fallbackStartPositionMs: Long? = null
        private set
    var probeAttempted: Boolean = false
        private set
    var resumeGeneration: Int = 0
        private set
    private val budget = PlaybackRepairBudget(limit = 1)
    private var observedPlayback = false
    private var lastRenderedPositionMs: Long? = null
    private var lastBufferedPositionMs: Long? = null
    private var stalledSinceMs: Long? = null

    fun onReady() {
        fallbackStartPositionMs = null
    }

    fun observe(positionMs: Long, playing: Boolean) {
        budget.observe(positionMs, playing)
    }

    fun onSeek() {
        lastRenderedPositionMs = null
        resetStallTimer()
        budget.resetProgress()
    }

    fun resetStallTimer() {
        lastBufferedPositionMs = null
        stalledSinceMs = null
    }

    /** After playback advances, give a still position and buffer 20 seconds before reopening. */
    fun onProgressSample(
        nowMs: Long,
        positionMs: Long,
        bufferedPositionMs: Long,
        durationMs: Long,
        rendering: Boolean,
        mayRecover: Boolean,
    ): Boolean {
        val previousPosition = lastRenderedPositionMs
        lastRenderedPositionMs = positionMs.takeIf { rendering }
        if (rendering && previousPosition != null && positionMs > previousPosition) observedPlayback = true
        if (!observedPlayback || !mayRecover || positionMs !in 0L until durationMs) {
            resetStallTimer()
            return false
        }
        val previousBufferedPosition = lastBufferedPositionMs
        lastBufferedPositionMs = bufferedPositionMs
        if ((rendering && previousPosition != positionMs) || previousBufferedPosition != bufferedPositionMs) {
            stalledSinceMs = nowMs
            return false
        }
        val stalledSince = stalledSinceMs ?: nowMs.also { stalledSinceMs = it }
        if (nowMs - stalledSince < NO_PROGRESS_TIMEOUT_MS) return false
        return reopenAt(positionMs)
    }

    fun prepareStartPositionMs(decoderFallbackMs: Long? = null): Long? =
        decoderFallbackMs ?: fallbackStartPositionMs ?: initialPositionMs?.takeIf { it > 0L }

    fun isReopening(decoderFallbackMs: Long? = null): Boolean =
        decoderFallbackMs != null || fallbackStartPositionMs != null

    fun onFailure(failure: PlaybackSourceFailure, positionMs: Long, durationMs: Long): Boolean {
        val reopenAtMs = stalledReopenPositionMs(
            failure = failure,
            positionMs = positionMs,
            durationMs = durationMs,
            resumeAlreadyAttempted = false,
        ) ?: return false
        return reopenAt(reopenAtMs)
    }

    private fun reopenAt(positionMs: Long): Boolean {
        if (!budget.tryBegin()) return false
        resetStallTimer()
        probeAttempted = true
        fallbackStartPositionMs = positionMs
        resumeGeneration += 1
        return true
    }

    fun retryMimeProbe() {
        probeAttempted = false
    }

    fun markMimeProbe() {
        probeAttempted = true
    }

    private companion object {
        const val NO_PROGRESS_TIMEOUT_MS = 20_000L
    }
}

internal fun stalledReopenPositionMs(
    failure: PlaybackSourceFailure,
    positionMs: Long,
    durationMs: Long,
    resumeAlreadyAttempted: Boolean,
): Long? {
    val stalled = failure == PlaybackSourceFailure.ClosedStream ||
        failure == PlaybackSourceFailure.ReadPositionOutOfRange ||
        failure == PlaybackSourceFailure.ConnectionInterrupted
    if (!stalled || resumeAlreadyAttempted || durationMs <= 0L || positionMs < 0L) return null
    return positionMs
}

internal fun useVodCacheForSource(
    vodCacheEnabled: Boolean,
    youtubeChunked: Boolean,
    adaptive: Boolean,
    loopback: Boolean,
): Boolean = vodCacheEnabled && !youtubeChunked && !adaptive && !loopback
