package com.nuvio.app.features.trakt

import com.nuvio.app.features.tracking.TrackingRefreshIntent
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal const val TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS = 5 * 60_000L
internal const val TRAKT_ERROR_RETRY_INTERVAL_MS = 60_000L

// Activity checks and parallel library reads share deadlines, even across a profile reload.
internal class TraktActivityLimits(private val timeSource: TimeSource = TimeSource.Monotonic) {
    private class Limit(val profileId: Int, var account: String?, val until: TimeMark)
    private val lock = SynchronizedObject()
    private val limits = mutableListOf<Limit>()

    fun record(profileId: Int, account: String?, retryAfterMs: Long) = synchronized(lock) {
        limits += Limit(profileId, account, timeSource.markNow() + retryAfterMs.milliseconds)
    }

    fun isLimited(profileId: Int, account: String?): Boolean = synchronized(lock) {
        limits.removeAll { it.until.hasPassedNow() }
        if (account == null) return@synchronized limits.any { it.profileId == profileId }

        // Login can save tokens before the account name is available.
        limits.filter { it.profileId == profileId && it.account == null }.forEach { it.account = account }
        limits.any { it.account == account }
    }
}

internal fun shouldRunTraktRefresh(
    intent: TrackingRefreshIntent,
    lastCheckedAtEpochMs: Long?,
    nowEpochMs: Long,
    failedAtEpochMs: Long?,
    automaticIntervalMs: Long = TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS,
    errorRetryIntervalMs: Long = TRAKT_ERROR_RETRY_INTERVAL_MS,
): Boolean {
    if (intent != TrackingRefreshIntent.AUTOMATIC) return true
    if (failedAtEpochMs != null) {
        val sinceFailureMs = nowEpochMs - failedAtEpochMs
        return sinceFailureMs < 0L || sinceFailureMs >= errorRetryIntervalMs
    }
    if (lastCheckedAtEpochMs == null) return true
    val elapsedMs = nowEpochMs - lastCheckedAtEpochMs
    return elapsedMs < 0L || elapsedMs >= automaticIntervalMs
}
