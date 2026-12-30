package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay

private const val IDLE_AFTER_MS = 5_000L

@Composable
internal fun rememberDownloadSpeeds(items: List<DownloadItem>): Map<String, Long> {
    val tracker = remember { DownloadSpeedTracker() }
    LaunchedEffect(items) {
        tracker.update(items)
        // A blocked read sends no progress events. Sleep until the next deadline,
        // then stop once all visible rates have expired.
        while (true) {
            val waitMs = tracker.expireIdle(DownloadsClock.nowEpochMs()) ?: break
            delay(waitMs)
        }
    }
    return tracker.speeds
}

internal class DownloadSpeedTracker {
    private val samples = mutableMapOf<String, Sample>()
    // Missing = measuring. Zero = waiting for more bytes. Positive = measured rate.
    val speeds = mutableStateMapOf<String, Long>()

    fun update(items: List<DownloadItem>) {
        val active = items.filter {
            it.status == DownloadStatus.Downloading && it.stage == null &&
                it.downloadedBytes > 0L && it.downloadedBytes != it.totalBytes
        }
        val activeIds = active.mapTo(mutableSetOf()) { it.id }
        samples.keys.retainAll(activeIds)
        speeds.keys.filterNot { it in activeIds }.forEach(speeds::remove)
        active.forEach { item ->
            val previous = samples[item.id]
            // A metadata-only update must not postpone the idle deadline.
            if (previous?.bytes == item.downloadedBytes) return@forEach
            samples[item.id] = Sample(item.downloadedBytes, item.updatedAtEpochMs)
            if (previous == null) return@forEach
            val elapsedMs = item.updatedAtEpochMs - previous.atEpochMs
            val receivedBytes = item.downloadedBytes - previous.bytes
            val current = speeds[item.id]
            if (receivedBytes < 0L || elapsedMs <= 0L || elapsedMs >= IDLE_AFTER_MS || current == 0L) {
                speeds.remove(item.id)
                return@forEach
            }
            val bytesPerSecond = (receivedBytes * 1_000L / elapsedMs).coerceAtLeast(1L)
            speeds[item.id] = if (current == null) bytesPerSecond else (current * 7L + bytesPerSecond * 3L) / 10L
        }
    }

    fun expireIdle(nowMs: Long): Long? {
        var next: Long? = null
        for ((id, sample) in samples) {
            if (speeds[id] == 0L) continue
            val age = nowMs - sample.atEpochMs
            if (age < 0L || age >= IDLE_AFTER_MS) {
                speeds[id] = 0L
            } else {
                next = minOf(next ?: IDLE_AFTER_MS, IDLE_AFTER_MS - age)
            }
        }
        return next
    }

    private data class Sample(val bytes: Long, val atEpochMs: Long)
}
