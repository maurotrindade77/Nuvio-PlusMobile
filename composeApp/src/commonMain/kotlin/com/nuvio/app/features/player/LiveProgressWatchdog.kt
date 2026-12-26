package com.nuvio.app.features.player

internal class LiveProgressWatchdog {
    private var lastPosition: Long? = null
    private var video: Int? = null
    private var audio: Int? = null
    private var progressed = false
    private var lastAdvanceAt: Long? = null

    fun resetTiming() {
        video = null
        audio = null
        lastPosition = null
        lastAdvanceAt = null
    }

    fun shouldRecover(
        now: Long, position: Long, rendering: Boolean, eligible: Boolean,
        videoFrames: Int? = null, audioBuffers: Int? = null,
    ): Boolean {
        if (!eligible) {
            resetTiming()
            return false
        }
        val previous = lastPosition
        lastPosition = position.takeIf { rendering }
        val output = (videoFrames != null && videoFrames > (video ?: videoFrames)) ||
            (audioBuffers != null && audioBuffers > (audio ?: audioBuffers))
        video = videoFrames
        audio = audioBuffers
        if (rendering && (output || (previous != null && position > previous))) {
            progressed = true
            lastAdvanceAt = now
        }
        if (!progressed) return false
        val lastAdvance = lastAdvanceAt ?: now.also { lastAdvanceAt = it }
        return now - lastAdvance >= 20_000L
    }
}
