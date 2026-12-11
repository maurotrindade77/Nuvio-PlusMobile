package com.nuvio.app.features.player

/** Remembers the last legitimate timeline for the selected VOD source. */
internal class VodPlaybackContinuity {
    private var durationMs = 0L
    private var positionMs = 0L
    private var previousPlayingPosition: Long? = null
    private var progressed = false

    fun onSeek() {
        previousPlayingPosition = null
    }

    fun observe(snapshot: PlayerPlaybackSnapshot): PlayerPlaybackSnapshot {
        if (snapshot.isLive) return snapshot
        if (progressed && positionMs < durationMs - 2_000L && snapshot.durationMs in 1L..30_000L) {
            return snapshot.copy(
                isEnded = false,
                vodInterrupted = snapshot.isEnded,
                positionMs = positionMs,
                durationMs = durationMs,
            )
        }
        if (snapshot.durationMs >= 120_000L) {
            val previous = previousPlayingPosition
            if (snapshot.isPlaying && previous != null &&
                snapshot.positionMs - previous in 1L..2_000L
            ) progressed = true
            previousPlayingPosition = snapshot.positionMs.takeIf { snapshot.isPlaying }
            durationMs = snapshot.durationMs
            positionMs = snapshot.positionMs
        }
        return snapshot
    }
}
