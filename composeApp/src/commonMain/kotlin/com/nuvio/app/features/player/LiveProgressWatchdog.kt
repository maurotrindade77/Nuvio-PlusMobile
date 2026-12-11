package com.nuvio.app.features.player

internal class LiveProgressWatchdog {
    private var lastPosition: Long? = null
    private var progressed = false
    private var lastAdvanceAt: Long? = null

    fun resetTiming() {
        lastPosition = null
        lastAdvanceAt = null
    }

    fun shouldRecover(now: Long, position: Long, rendering: Boolean, eligible: Boolean): Boolean {
        if (!eligible) {
            resetTiming()
            return false
        }
        val previous = lastPosition
        lastPosition = position.takeIf { rendering }
        if (rendering && previous != null && position - previous in 1L..2_000L) {
            progressed = true
            lastAdvanceAt = now
        }
        if (!progressed) return false
        val lastAdvance = lastAdvanceAt ?: now.also { lastAdvanceAt = it }
        return now - lastAdvance >= 20_000L
    }
}
