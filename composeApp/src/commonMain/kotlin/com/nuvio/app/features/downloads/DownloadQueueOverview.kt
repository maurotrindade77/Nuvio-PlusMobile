package com.nuvio.app.features.downloads

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioTypeScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal fun List<DownloadItem>.forSavedSeason(season: Int?): List<DownloadItem> =
    if (season == null) this else filter { it.isEpisode && it.seasonNumber == season }

@Composable
internal fun DownloadSeasonRow(seasons: List<Int>, selected: Int?, select: (Int?) -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { select(null) },
            label = { Text(stringResource(Res.string.downloads_all_seasons)) },
        )
        for (season in seasons) {
            FilterChip(
                selected = selected == season,
                onClick = { select(season.takeUnless { it == selected }) },
                label = {
                    Text(if (season == 0) stringResource(Res.string.episodes_specials)
                        else stringResource(Res.string.episodes_season, season))
                },
            )
        }
    }
}

internal data class QueueOverview(
    val count: Int,
    val bytesRemaining: Long,
    val unknownSizes: Int,
    val bytesPerSecond: Long,
    val secondsRemaining: Long?,
)

private fun Long.plusClamped(value: Long): Long = this + minOf(value, Long.MAX_VALUE - this)

// Round up instead of displaying zero just before the last packet arrives.
internal fun remainingSeconds(bytes: Long, rate: Long): Long? =
    if (bytes <= 0L || rate <= 0L) null else (bytes - 1L) / rate + 1L

internal fun List<DownloadItem>.queueOverview(speeds: Map<String, Long>): QueueOverview {
    var remaining = 0L
    var rate = 0L
    var count = 0
    var unknown = 0
    var longest = 0L
    var estimating = true
    for (item in this) {
        if (item.status != DownloadStatus.Downloading) continue
        count++
        val total = item.totalBytes
        val received = item.downloadedBytes.coerceAtLeast(0L)
        val sizeKnown = total != null && total > 0L && total >= received
        if (!sizeKnown) unknown++
        val bytes = if (sizeKnown) checkNotNull(total) - received else 0L
        remaining = remaining.plusClamped(bytes)
        val speed = if (item.stage == null && received > 0 && (!sizeKnown || bytes > 0))
            (speeds[item.id] ?: 0L).coerceAtLeast(0L) else 0L
        rate = rate.plusClamped(speed)
        // Parallel requests finish when the slowest one finishes. Do not
        // estimate while a pending request lacks a measured rate or size.
        if (!sizeKnown || (bytes > 0L && speed == 0L)) estimating = false
        longest = maxOf(longest, remainingSeconds(bytes, speed) ?: 0L)
    }
    return QueueOverview(count, remaining, unknown, rate, longest.takeIf { estimating && it > 0L })
}

// Only operate on the displayed selection. A pending HTTP decision must be
// handled individually unless the user has already enabled AlwaysAllow.
internal fun List<DownloadItem>.queueActionIds(pause: Boolean, allowHttp: Boolean): List<String> =
    filter {
        if (pause) it.status == DownloadStatus.Downloading
        else it.status == DownloadStatus.Paused && (allowHttp || !it.pendingHttpDecision)
    }.map { it.id }.distinct()

@Composable
internal fun downloadTimeLeft(seconds: Long): String =
    if (seconds < 60L) stringResource(Res.string.downloads_seconds_left, seconds.toInt())
    else formatTimeLeft(seconds.coerceAtMost(Long.MAX_VALUE / 1000L) * 1000L)

@Composable
internal fun DownloadQueueOverview(items: List<DownloadItem>, speeds: Map<String, Long>) {
    val overview = items.queueOverview(speeds)
    if (overview.count == 0) return
    val freeSpace by produceState<Long?>(null) {
        while (true) {
            value = withContext(Dispatchers.Default) { DownloadsPlatformDownloader.availableSpace() }
            delay(30_000L)
        }
    }
    val free = freeSpace?.takeIf { it >= 0L }
    val size = formatBytes(overview.bytesRemaining)
    val remainingText = when {
        overview.bytesRemaining <= 0L -> null
        overview.unknownSizes > 0 -> stringResource(Res.string.downloads_remaining_min, size)
        else -> stringResource(Res.string.downloads_remaining, size)
    }
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
        if (overview.count > 1) {
            Text(
                text = listOfNotNull(
                    stringResource(Res.string.downloads_downloading_count, overview.count),
                    if (overview.bytesPerSecond > 0L)
                        stringResource(Res.string.downloads_speed, formatBytes(overview.bytesPerSecond)) else null,
                    overview.secondsRemaining?.let { downloadTimeLeft(it) },
                ).joinToString(DownloadTextSeparator),
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = MaterialTheme.nuvio.colors.textSecondary,
            )
        }
        val detail = listOfNotNull(
            remainingText,
            free?.let { stringResource(Res.string.vod_available, formatBytes(it)) },
        ).joinToString(DownloadTextSeparator)
        if (detail.isNotEmpty()) {
            Text(
                text = detail,
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = MaterialTheme.nuvio.colors.textSecondary,
            )
        }
        if (free != null && overview.bytesRemaining > free) {
            Text(
                text = stringResource(Res.string.downloads_queue_storage_warning),
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
