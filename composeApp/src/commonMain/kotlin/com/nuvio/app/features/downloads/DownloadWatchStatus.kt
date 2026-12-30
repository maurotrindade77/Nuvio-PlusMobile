package com.nuvio.app.features.downloads

import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.resolveProgressForVideo

internal data class DownloadWatchStatus(
    val isWatched: Boolean = false,
    val progress: Float = 0f,
    val remainingMs: Long = 0L,
    val lastUpdatedEpochMs: Long = 0L,
    val canResume: Boolean = progress > 0f,
)

// Build once for a history snapshot, even while transfer progress updates the list.
internal class DownloadProgressIndex(entries: List<WatchProgressEntry>) {
    private val byVideoId = entries.groupBy { it.videoId }

    fun find(item: DownloadItem): WatchProgressEntry? =
        byVideoId[item.videoId]?.resolveProgressForVideo(
            videoId = item.videoId,
            parentMetaId = item.parentMetaId,
            seasonNumber = item.seasonNumber,
            episodeNumber = item.episodeNumber,
        )
}

internal fun DownloadItem.watchStatus(index: DownloadProgressIndex): DownloadWatchStatus {
    val entry = index.find(this)
    if (entry != null && entry.isResumable && (entry.progressFraction > 0f || entry.lastPositionMs > 0L)) {
        return DownloadWatchStatus(
            progress = entry.progressFraction,
            lastUpdatedEpochMs = entry.lastUpdatedEpochMs,
            canResume = true,
            remainingMs = if (entry.durationMs > 0L) {
                (entry.durationMs - entry.lastPositionMs).coerceAtLeast(0L)
            } else {
                0L
            },
        )
    }
    return DownloadWatchStatus(
        isWatched = entry?.isEffectivelyCompleted == true || WatchedRepository.isWatched(
            id = parentMetaId,
            type = parentMetaType,
            season = seasonNumber,
            episode = episodeNumber,
        ),
    )
}

internal fun List<DownloadItem>.offlineSuggestion(
    statuses: Map<String, DownloadWatchStatus>,
    unavailableIds: Set<String> = emptySet(),
): DownloadItem? {
    val available = filter {
        it.isEpisode && it.isPlayable && it.id !in unavailableIds && statuses[it.id]?.isWatched == false
    }
    return available.filter { statuses.getValue(it.id).canResume }
        .maxByOrNull { statuses.getValue(it.id).lastUpdatedEpochMs }
        ?: available.minWithOrNull(compareBy({ it.seasonNumber == 0 }, { it.seasonNumber }, { it.episodeNumber }))
}
