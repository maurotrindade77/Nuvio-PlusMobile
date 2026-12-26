package com.nuvio.app.features.player

import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.time.TimeSource

/** Shared only with an equivalent source returned by the active add-on. Main thread only. */
internal class LiveManifestSession(
    private val now: () -> Long = { renewalClock.elapsedNow().inWholeMilliseconds },
) {
    enum class Step { Reload, Renew, Stop }

    val plan = LiveSourcePlan()
    private val budget = PlaybackRepairBudget(limit = 1)
    private var started: Long? = null
    private var usedRenewal = false
    private var resumed = false

    val tracking get() = started != null
    val active get() = tracking && !resumed
    val elapsedMs get() = started?.let { (now() - it).coerceAtLeast(0L) } ?: 0L
    val remainingMs get() = (40_000L - elapsedMs).coerceAtLeast(0L)

    // Called after a terminal error or confirmed starvation, never for each network retry.
    fun next(): Step {
        if (budget.tryBegin()) {
            started = now()
            resumed = false
            usedRenewal = false
            return Step.Reload
        }
        if (usedRenewal || remainingMs == 0L) return Step.Stop
        usedRenewal = true
        resumed = false
        return Step.Renew
    }

    fun observe(position: Long, playing: Boolean, readyPaused: Boolean): Boolean {
        if (started == null) return false
        val recovered = !resumed && (playing || readyPaused)
        if (recovered) resumed = true
        if (budget.observe(position, playing)) {
            plan.stable()
            started = null
            usedRenewal = false
        }
        return recovered
    }

    fun resetProgress() = budget.resetProgress()

    private companion object {
        val renewalClock = TimeSource.Monotonic.markNow()
    }
}

internal class LiveManifestActions(
    val session: LiveManifestSession,
    val current: () -> Boolean,
    val prepare: suspend (onLookup: () -> Unit) -> LiveChoices?,
    val applyChoice: (com.nuvio.app.features.streams.StreamItem) -> Boolean,
    val failure: (renew: Boolean) -> Unit,
)

internal val LocalLiveManifestActions = staticCompositionLocalOf<LiveManifestActions?> { null }
