package com.nuvio.app.features.player

import kotlin.time.TimeSource

/**
 * Rearms after 15 seconds of actual playback progress. READY, buffering, changes of URL,
 * and large position jumps do not count as progress.
 */
internal class PlaybackRepairBudget(private val limit: Int) {
    private var attempts = 0
    private var previousPositionMs: Long? = null
    private var progressMs = 0L

    fun tryBegin(): Boolean {
        if (attempts >= limit) return false
        attempts++
        resetProgress()
        return true
    }

    fun observe(positionMs: Long, playing: Boolean): Boolean {
        if (!playing || positionMs < 0L) {
            resetProgress()
            return false
        }
        val delta = previousPositionMs?.let { positionMs - it }
        previousPositionMs = positionMs
        when {
            delta == null -> Unit
            delta in 0..2_000L -> progressMs += delta
            else -> progressMs = 0
        }
        if (progressMs < 15_000L || attempts == 0) return false
        attempts = 0
        progressMs = 0
        return true
    }

    fun resetProgress() {
        previousPositionMs = null
        progressMs = 0
    }

    fun reset() {
        attempts = 0
        resetProgress()
    }
}

private val renewalClockOrigin = TimeSource.Monotonic.markNow()

internal class PlaybackLinkRenewal(
    private val elapsedMs: () -> Long = { renewalClockOrigin.elapsedNow().inWholeMilliseconds },
) {
    private val budget = PlaybackRepairBudget(limit = 2)
    private val triedUrls = mutableSetOf<String>()
    private var lastQueryMs: Long? = null

    fun reserveLookup(): Boolean {
        val now = elapsedMs()
        if (lastQueryMs?.let { now - it < 60_000L } == true) return false
        lastQueryMs = now
        return true
    }

    fun reject(url: String) { triedUrls += url.substringBefore('#') }

    fun begin(failedUrl: String): Boolean {
        if (!accepts(failedUrl)) return false
        val previous = lastQueryMs
        if (!reserveLookup()) return false
        if (!budget.tryBegin()) {
            lastQueryMs = previous
            return false
        }
        reject(failedUrl)
        return true
    }

    fun accepts(url: String): Boolean = url.isNotBlank() && url.substringBefore('#') !in triedUrls

    fun observe(positionMs: Long, playing: Boolean) {
        if (budget.observe(positionMs, playing)) triedUrls.clear()
    }

    fun resetProgress() = budget.resetProgress()

    fun reset() {
        budget.reset()
        triedUrls.clear()
    }

    fun resetSession() {
        reset()
        lastQueryMs = null
    }
}
