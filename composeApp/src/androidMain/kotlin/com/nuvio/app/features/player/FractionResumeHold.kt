package com.nuvio.app.features.player

import java.util.Locale

internal class FractionResumeHold(var fraction: Float?) {
    var seekIssued: Boolean = false
    val isHolding: Boolean get() = fraction != null
}

internal fun Float?.resumeStartFraction(startPositionMs: Long): Float? =
    this?.takeIf { startPositionMs <= 0L && it > 0f && it < 1f }

internal fun PlayerPlaybackSnapshot.withFractionResumeHold(hold: FractionResumeHold): PlayerPlaybackSnapshot =
    if (hold.isHolding) copy(isLoading = true) else this

internal fun mpvResumeOption(positionMs: Long, fraction: Float?): String? {
    if (positionMs > 0L) return String.format(Locale.US, "start=+%.3f", positionMs / 1000.0)
    val progress = fraction.resumeStartFraction(positionMs) ?: return null
    return String.format(Locale.US, "start=%.4f%%", progress * 100f)
}
