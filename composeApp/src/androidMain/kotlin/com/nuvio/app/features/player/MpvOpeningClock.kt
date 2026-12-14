package com.nuvio.app.features.player

/** One compatibility intervention per load. A single advancing frame cannot prove stability. */
internal class MpvOpeningClock {
    private var sameSince = 0L
    private var frameSince = 0L
    private var lastPosition: Long? = null
    private var lastFrame: Int? = null
    private var exhausted = false

    fun needsCompatibilityOutput(now: Long, position: Long, ready: Boolean, frame: Int? = null): Boolean {
        if (exhausted) return false
        val previous = lastPosition
        val reset = !ready || previous == null || position < previous || position - previous > 2000
        if (reset || previous != position) sameSince = now
        if (reset || frame == null || frame != lastFrame) frameSince = now
        // Discard the first stale sample on a backward seek.
        lastPosition = position.takeIf { ready && (previous == null || position >= previous) }
        lastFrame = frame.takeIf { ready }
        if (reset || (now - sameSince < 3000 && now - frameSince < 3000)) return false
        exhausted = true
        return true
    }
}
