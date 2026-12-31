package com.nuvio.app.features.downloads

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.NuvioTokens
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal enum class DownloadFilter {
    All, Continue, Unstarted, Failed, Paused, Downloading, Watched,
}

internal fun DownloadItem.libraryFilter(
    statuses: Map<String, DownloadWatchStatus>,
    unavailableIds: Set<String>,
): DownloadFilter? = when (status) {
    DownloadStatus.Failed -> DownloadFilter.Failed
    DownloadStatus.Paused -> DownloadFilter.Paused
    DownloadStatus.Downloading -> DownloadFilter.Downloading
    DownloadStatus.Completed -> {
        val watch = statuses[id]
        when {
            !isPlayable || id in unavailableIds || watch == null -> null
            watch.isWatched -> DownloadFilter.Watched
            watch.canResume -> DownloadFilter.Continue
            else -> DownloadFilter.Unstarted
        }
    }
}

internal fun List<DownloadItem>.filteredDownloads(
    filter: DownloadFilter,
    statuses: Map<String, DownloadWatchStatus>,
    unavailableIds: Set<String>,
): List<DownloadItem> {
    if (filter == DownloadFilter.All) return this
    val results = this.filter { it.libraryFilter(statuses, unavailableIds) == filter }
    return when (filter) {
        DownloadFilter.Continue -> results.sortedByDescending { statuses.getValue(it.id).lastUpdatedEpochMs }
        DownloadFilter.Unstarted, DownloadFilter.Watched ->
            results.sortedWith(compareBy({ it.title }, { it.parentMetaId }, { it.seasonNumber }, { it.episodeNumber }))
        else -> results
    }
}

@Composable
internal fun DownloadFilterRow(
    counts: Map<DownloadFilter, Int>,
    selected: DownloadFilter,
    onSelect: (DownloadFilter) -> Unit,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
    ) {
        for (filter in DownloadFilter.entries) {
            val count = counts[filter] ?: 0
            if (count == 0 && filter != selected && filter != DownloadFilter.All) continue
            val label = stringResource(
                when (filter) {
                    DownloadFilter.All -> Res.string.downloads_filter_all
                    DownloadFilter.Continue -> Res.string.downloads_filter_continue
                    DownloadFilter.Unstarted -> Res.string.downloads_filter_unstarted
                    DownloadFilter.Failed -> Res.string.downloads_filter_failed
                    DownloadFilter.Paused -> Res.string.downloads_filter_paused
                    DownloadFilter.Downloading -> Res.string.downloads_filter_downloading
                    DownloadFilter.Watched -> Res.string.downloads_filter_watched
                },
            )
            FilterChip(
                selected = selected == filter,
                onClick = { onSelect(if (filter == selected) DownloadFilter.All else filter) },
                label = { Text(if (filter == DownloadFilter.All) label else "$label ($count)") },
            )
        }
    }
}

// Only report internal gaps in one regular season. Do not infer a season's
// boundaries or allocate a list of all missing numbers for sparse catalogues.
internal fun List<DownloadItem>.missingSavedEpisodeRanges(): List<IntRange> {
    val saved = filter { it.isEpisode && it.isPlayable && (it.episodeNumber ?: 0) > 0 }
    val first = saved.firstOrNull() ?: return emptyList()
    if ((first.seasonNumber ?: 0) <= 0 || saved.any {
            it.parentMetaId != first.parentMetaId || it.seasonNumber != first.seasonNumber
        }
    ) return emptyList()
    return saved.mapNotNull { it.episodeNumber }.distinct().sorted().zipWithNext()
        .mapNotNull { (left, right) -> if (right - left > 1) left + 1 until right else null }
}

internal fun List<IntRange>.episodeGapLabel(): String = joinToString(", ", limit = 4, truncated = "…") {
    if (it.first == it.last) "E${it.first}" else "E${it.first}–E${it.last}"
}
