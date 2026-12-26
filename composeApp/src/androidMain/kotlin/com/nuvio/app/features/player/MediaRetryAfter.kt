package com.nuvio.app.features.player

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UriUtil
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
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
    if (header.all { it in '0'..'9' }) {
        val seconds = header.toLongOrNull() ?: Long.MAX_VALUE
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
    private val segments = SegmentRecovery()
    private val lastWait = java.util.concurrent.atomic.AtomicReference<Pair<Long, Long>?>(null)

    fun takeSegmentWait(taskId: Long): Long? {
        val value = lastWait.get() ?: return null
        return value.second.takeIf { value.first == taskId && lastWait.compareAndSet(value, null) }
    }
    @Volatile private var window: Pair<HlsMediaPlaylist, Long>? = null
    @Volatile var userDelayed = false

    fun updateWindow(playlist: HlsMediaPlaylist?, defaultPosition: Long) {
        window = playlist?.let { it to defaultPosition }
    }

    private fun segmentDelay(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long? {
        val (list, start) = window ?: return null
        val http = info.exception.findCause<HttpDataSource.InvalidResponseCodeException>() ?: return null
        if (http.responseCode != 404 || info.mediaLoadData.dataType != C.DATA_TYPE_MEDIA ||
            info.mediaLoadData.trackType == C.TRACK_TYPE_AUDIO || info.mediaLoadData.trackType == C.TRACK_TYPE_TEXT ||
            http.headerFields.keys.any { it.equals("Retry-After", true) }) return null
        val uri = http.dataSpec.uri.toString()
        val direct = info.loadEventInfo.uri == http.dataSpec.uri &&
            http.headerFields.none { (key, values) ->
                key.equals("Age", true) || (key.equals("X-Cache", true) && values.any { it.contains("hit", true) })
            }
        val index = list.segments.indices.singleOrNull { i ->
            val segment = list.segments[i]
            !segment.hasGapTag && UriUtil.resolve(list.baseUri, segment.url) == uri
        } ?: return null
        val clip = list.segments[index]
        val startMs = clip.relativeStartTimeUs / 1000L
        val recommended = start in startMs until (startMs + clip.durationUs / 1000L)
        val successors = list.segments.drop(index + 1).take(2)
        val eligible = direct && !userDelayed && recommended && successors.size == 2 && successors.all {
            !it.hasGapTag && it.relativeDiscontinuitySequence == clip.relativeDiscontinuitySequence
        }
        return segments.delay(info.loadEventInfo.loadTaskId, info.errorCount, list.mediaSequence, eligible)
    }

    private val notBeforeMs = AtomicLong(0L)

    fun remainingMs(): Long = (notBeforeMs.get() - clock()).coerceAtLeast(0L)

    internal fun observe(status: Int, headers: Map<String, List<String>>): Boolean {
        if (status != 429 && status != 503 && status != 404) return false
        val value = headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }?.value?.firstOrNull()
        val delay = retryAfterDelayMs(value, wallClock()) ?: return false
        deferFor(delay)
        return true
    }

    fun deferFor(delay: Long) {
        val now = clock()
        notBeforeMs.accumulateAndGet(now + minOf(delay, Long.MAX_VALUE - now), ::maxOf)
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
        if (!observe(loadErrorInfo)) {
            val base = super.getRetryDelayMsFor(loadErrorInfo)
            if (base == C.TIME_UNSET) return base
            val wait = segmentDelay(loadErrorInfo)?.let { maxOf(base, it) } ?: return base
            lastWait.set(loadErrorInfo.loadEventInfo.loadTaskId to wait)
            return wait
        }
        val wait = remainingMs()
        // Media3 can retry short delays. Longer limits remain active for a manual retry.
        return if (wait <= 30_000L) maxOf(wait, super.getRetryDelayMsFor(loadErrorInfo)) else C.TIME_UNSET
    }
}

/** Never add attempts. Only shorten the third wait after observed movement then a repeated window. */
internal class SegmentRecovery {
    private var task = -1L
    private var first = -1L
    private var advanced: Long? = null
    private var shortened = false

    @Synchronized
    fun delay(id: Long, failure: Int, sequence: Long, recommended: Boolean): Long? {
        if (id != task || failure == 1) {
            task = id
            first = sequence
            advanced = null
            shortened = false
        }
        return when (failure) {
            1 -> 2_000L
            2 -> {
                advanced = sequence.takeIf { recommended && it > first }
                5_000L
            }
            3 -> {
                shortened = recommended && advanced == sequence
                if (shortened) 10_000L else 15_000L
            }
            // Only used if the loader permits a fourth retry.
            4 -> if (shortened && recommended && advanced == sequence) 35_000L else 30_000L
            else -> null
        }
    }
}
