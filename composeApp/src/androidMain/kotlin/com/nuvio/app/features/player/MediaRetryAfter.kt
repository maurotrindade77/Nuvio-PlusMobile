package com.nuvio.app.features.player

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.nuvio.app.core.auth.findCause
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

internal fun retryAfterDelayMs(value: String?, wallClockMs: Long): Long? {
    val header = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    header.toLongOrNull()?.let { seconds ->
        if (seconds < 0) return null
        return seconds.coerceAtMost(Long.MAX_VALUE / 1000L) * 1000L
    }
    return runCatching {
        (ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - wallClockMs)
            .coerceAtLeast(0L)
    }.getOrNull()
}

@OptIn(UnstableApi::class)
internal class MediaRetryAfter(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
) : DefaultLoadErrorHandlingPolicy() {
    private val notBeforeMs = AtomicLong(0L)

    fun remainingMs(): Long = (notBeforeMs.get() - clock()).coerceAtLeast(0L)

    internal fun observe(status: Int, headers: Map<String, List<String>>): Boolean {
        if (status != 429 && status != 503) return false
        val value = headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }?.value?.firstOrNull()
        val delay = retryAfterDelayMs(value, wallClock()) ?: return false
        val now = clock()
        notBeforeMs.accumulateAndGet(now + minOf(delay, Long.MAX_VALUE - now), ::maxOf)
        return true
    }

    private fun observe(errorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Boolean {
        val error = errorInfo.exception.findCause<HttpDataSource.InvalidResponseCodeException>() ?: return false
        return observe(error.responseCode, error.headerFields)
    }

    override fun getFallbackSelectionFor(
        fallbackOptions: LoadErrorHandlingPolicy.FallbackOptions,
        loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo,
    ): LoadErrorHandlingPolicy.FallbackSelection? =
        if (loadErrorInfo.exception.findCause<MediaTransportException>() != null || observe(loadErrorInfo)) null else super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo)

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        if (loadErrorInfo.exception.findCause<MediaTransportException>() != null) return C.TIME_UNSET
        if (!observe(loadErrorInfo)) return super.getRetryDelayMsFor(loadErrorInfo)
        val wait = remainingMs()
        // Media3 can retry short delays. Longer limits remain active for a manual retry.
        return if (wait <= 30_000L) maxOf(wait, super.getRetryDelayMsFor(loadErrorInfo)) else C.TIME_UNSET
    }
}
