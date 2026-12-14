package com.nuvio.app.features.player

/** Samples run on the MPV command dispatcher. Ignore legitimate pauses and missing surfaces. */
internal class MpvOpeningClock {
    private var sameSince = 0L
    private var lastPosition: Long? = null
    private var exhausted = false

    fun needsCompatibilityOutput(now: Long, position: Long, ready: Boolean): Boolean {
        if (position >= 500) exhausted = true
        if (exhausted) return false
        if (!ready || lastPosition != position) {
            lastPosition = position.takeIf { ready }
            sameSince = now
            return false
        }
        if (now - sameSince < 3000) return false
        exhausted = true
        return true
    }
}
