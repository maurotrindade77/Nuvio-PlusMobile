package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_search
import nuvio.composeapp.generated.resources.downloads_gaps
import nuvio.composeapp.generated.resources.downloads_season_progress
import nuvio.composeapp.generated.resources.compose_search_empty_no_results_title
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.vod_http_block
import nuvio.composeapp.generated.resources.vod_http_once
import nuvio.composeapp.generated.resources.vod_http_redirect
import nuvio.composeapp.generated.resources.vod_http_redirect_title
import nuvio.composeapp.generated.resources.action_delete
import nuvio.composeapp.generated.resources.action_delete_confirm_message
import nuvio.composeapp.generated.resources.compose_settings_root_downloads_title
import nuvio.composeapp.generated.resources.downloads_continue_episode
import nuvio.composeapp.generated.resources.downloads_play_episode
import nuvio.composeapp.generated.resources.downloads_section_pending
import nuvio.composeapp.generated.resources.downloads_delete_message
import nuvio.composeapp.generated.resources.downloads_delete_title
import nuvio.composeapp.generated.resources.downloads_empty_message
import nuvio.composeapp.generated.resources.downloads_empty_title
import nuvio.composeapp.generated.resources.downloads_episodes
import nuvio.composeapp.generated.resources.downloads_open_directory
import nuvio.composeapp.generated.resources.downloads_missing_local_video
import nuvio.composeapp.generated.resources.downloads_open_directory_failed
import nuvio.composeapp.generated.resources.downloads_pause_selection
import nuvio.composeapp.generated.resources.downloads_resume_selection
import nuvio.composeapp.generated.resources.downloads_section_active
import nuvio.composeapp.generated.resources.downloads_section_downloaded
import nuvio.composeapp.generated.resources.downloads_show_downloads
import nuvio.composeapp.generated.resources.downloads_titles
import nuvio.composeapp.generated.resources.downloads_watched_count
import nuvio.composeapp.generated.resources.episodes_season
import nuvio.composeapp.generated.resources.episodes_specials
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    onOpenDownload: (DownloadItem) -> Boolean,
    onOpenDetails: (DownloadItem) -> Unit,
    onChooseSource: (DownloadItem) -> Unit,
    initialShowId: String? = null,
    onNavigateToShow: ((showId: String, title: String) -> Unit)? = null,
    onBackFromShow: (() -> Unit)? = null,
) {
    val uiState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchProgressState by remember {
        WatchProgressRepository.ensureLoaded()
        WatchProgressRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchedState by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    LaunchedEffect(uiState.completedItems.size) {
        DownloadsRepository.markCompletedSeen()
    }

    var selectedShowId by rememberSaveable(initialShowId) { mutableStateOf(initialShowId) }
    var actionsItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteItemId by rememberSaveable { mutableStateOf<String?>(null) }
    val speeds = rememberDownloadSpeeds(uiState.items)
    val progressIndex = remember(watchProgressState.entries) { DownloadProgressIndex(watchProgressState.entries) }
    // Reuse the history snapshot when only the number of bytes in flight changes.
    val savedItems = remember(uiState.items) { uiState.items.filter { it.isPlayable } }
    val statuses = remember(progressIndex, watchedState, savedItems) {
        savedItems.associate { it.id to it.watchStatus(progressIndex) }
    }
    val watchStatusOf = remember(statuses) {
        { item: DownloadItem -> statuses[item.id] ?: DownloadWatchStatus() }
    }
    val openDownloadsDirectoryFailedText = stringResource(Res.string.downloads_open_directory_failed)
    val selectedShowTitle = remember(selectedShowId, uiState.items) {
        selectedShowId?.let { showId ->
            uiState.items.firstOrNull { it.isEpisode && it.parentMetaId == showId }?.title
        }
    }
    // Storage can become unavailable after the library is loaded. Skip that
    // shortcut for this visit only, without removing the record or its URI.
    var unavailableIds by remember(selectedShowId) { mutableStateOf(emptySet<String>()) }
    val missingVideoText = stringResource(Res.string.downloads_missing_local_video)
    val onPlay: (DownloadItem) -> Unit = { item ->
        if (!onOpenDownload(item)) {
            unavailableIds = unavailableIds + item.id
            NuvioToastController.show(missingVideoText)
        } else if (item.id in unavailableIds) {
            unavailableIds = unavailableIds - item.id
        }
    }
    val onOpenActions: (DownloadItem) -> Unit = { actionsItemId = it.id }
    var redirectId by remember { mutableStateOf<String?>(null) }
    val onToggle: (DownloadItem) -> Unit = { item ->
        if (item.stage == DownloadStage.HttpRedirect && PlaybackHttpPolicy.state.value.mode != PlaybackHttpMode.AlwaysAllow) {
            redirectId = item.id
        } else item.toggleTransfer()
    }
    uiState.items.firstOrNull { it.id == redirectId && it.stage == DownloadStage.HttpRedirect }?.let { item ->
        val policy by PlaybackHttpPolicy.state.collectAsStateWithLifecycle()
        val blocked = policy.mode == PlaybackHttpMode.Block
        AlertDialog(
            onDismissRequest = { redirectId = null },
            title = { Text(stringResource(Res.string.vod_http_redirect_title)) },
            text = { Text(stringResource(if (blocked) Res.string.vod_http_block else Res.string.vod_http_redirect)) },
            confirmButton = {
                if (!blocked) TextButton(onClick = {
                    redirectId = null
                    DownloadsRepository.resumeDownload(item.id, approveRedirect = true)
                }) { Text(stringResource(Res.string.vod_http_once)) }
            },
            dismissButton = {
                TextButton(onClick = { redirectId = null }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    PlatformBackHandler(enabled = selectedShowId != null && onBackFromShow == null) {
        selectedShowId = null
    }

    var query by rememberSaveable(selectedShowId) { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val searchState = rememberLazyListState()
    var selectedFilter by rememberSaveable(selectedShowId) { mutableStateOf(DownloadFilter.All) }
    var selectedSeason by rememberSaveable(selectedShowId) { mutableStateOf<Int?>(null) }
    val showItems = remember(selectedShowId, uiState.items) {
        if (selectedShowId == null) uiState.items
        else uiState.items.filter { it.isEpisode && it.parentMetaId == selectedShowId }
    }
    val seasons = remember(selectedShowId, showItems) {
        if (selectedShowId == null) emptyList()
        else showItems.mapNotNull { it.seasonNumber }.distinct().sorted()
    }
    LaunchedEffect(seasons) {
        if (selectedSeason?.let { it !in seasons } == true) selectedSeason = null
    }
    val scopedItems = remember(showItems, selectedSeason) { showItems.forSavedSeason(selectedSeason) }
    val searchItems = remember(query, scopedItems) { scopedItems.searchDownloads(query.orEmpty()) }
    val counts = remember(searchItems, statuses, unavailableIds) {
        searchItems.mapNotNull { it.libraryFilter(statuses, unavailableIds) }.groupingBy { it }.eachCount()
    }
    val matches = remember(query, selectedFilter, searchItems, statuses, unavailableIds) {
        if (query.isNullOrBlank() && selectedFilter == DownloadFilter.All) null
        else searchItems.filteredDownloads(selectedFilter, statuses, unavailableIds)
    }
    PlatformBackHandler(enabled = selectedSeason != null) { selectedSeason = null }
    PlatformBackHandler(enabled = selectedFilter != DownloadFilter.All) { selectedFilter = DownloadFilter.All }
    PlatformBackHandler(enabled = query != null) { query = null }
    LaunchedEffect(query, selectedFilter, selectedSeason) { if (matches != null) searchState.scrollToItem(0) }
    NuvioScreen(listState = if (matches == null) listState else searchState) {
        stickyHeader {
            if (query != null) {
                DownloadSearchField(
                    query = query.orEmpty(),
                    onChange = { query = it },
                    onClose = { query = null },
                )
                return@stickyHeader
            }
            NuvioScreenHeader(
                title = if (selectedShowId == null) {
                    stringResource(Res.string.compose_settings_root_downloads_title)
                } else {
                    selectedShowTitle ?: stringResource(Res.string.downloads_show_downloads)
                },
                onBack = {
                    if (selectedFilter != DownloadFilter.All) {
                        selectedFilter = DownloadFilter.All
                    } else if (selectedSeason != null) {
                        selectedSeason = null
                    } else if (selectedShowId != null) {
                        onBackFromShow?.invoke() ?: run { selectedShowId = null }
                    } else {
                        onBack()
                    }
                },
                actions = {
                    if (uiState.items.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Search, stringResource(Res.string.downloads_search), tint = MaterialTheme.nuvio.colors.textPrimary)
                        }
                    }
                    IconButton(
                        onClick = {
                            if (!DownloadsPlatformDownloader.openDownloadsDirectory()) {
                                NuvioToastController.show(openDownloadsDirectoryFailedText)
                            }
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            tint = MaterialTheme.nuvio.colors.textPrimary,
                            contentDescription = stringResource(Res.string.downloads_open_directory),
                        )
                    }
                },
            )
        }

        val showId = selectedShowId
        if (seasons.size > 1) {
            item(key = "download_seasons") {
                DownloadSeasonRow(seasons, selectedSeason) { selectedSeason = it }
            }
        }
        if (selectedFilter != DownloadFilter.All || (searchItems.size > 1 && counts.isNotEmpty())) {
            item(key = "download_filters") {
                DownloadFilterRow(counts, selectedFilter) { selectedFilter = it }
            }
        }
        if (showId != null || matches != null) {
            val pending = (matches ?: scopedItems).filter { it.status != DownloadStatus.Completed }
            if (pending.any { it.status == DownloadStatus.Downloading } || pending.count { it.status == DownloadStatus.Paused } > 1) {
                item(key = "selection_queue") { DownloadQueueHeader(pending, speeds) }
            }
        }
        if (matches != null) {
            if (matches.isEmpty()) {
                item(key = "no_matches") {
                    DownloadsEmptyState(title = stringResource(Res.string.compose_search_empty_no_results_title))
                }
            }
            items(items = matches, key = { it.id }) { item ->
                when {
                    item.status != DownloadStatus.Completed -> ActiveDownloadRow(
                        item = item, speedBytesPerSecond = speeds[item.id], inShowPage = false,
                        onToggle = { onToggle(item) }, onOpenActions = { onOpenActions(item) },
                    )
                    item.isEpisode -> DownloadedEpisodeRow(
                        item = item, watchStatus = watchStatusOf(item), showSeriesTitle = true,
                        onPlay = { onPlay(item) }, onOpenActions = { onOpenActions(item) },
                    )
                    else -> DownloadedMovieRow(
                        item = item, watchStatus = watchStatusOf(item),
                        onPlay = { onPlay(item) }, onOpenActions = { onOpenActions(item) },
                    )
                }
            }
        } else if (showId == null) {
            downloadsRootContent(
                items = uiState.items,
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                onPlay = onPlay,
                onOpenShow = { item ->
                    onNavigateToShow?.invoke(item.parentMetaId, item.title) ?: run { selectedShowId = item.parentMetaId }
                },
                onToggle = onToggle,
                onOpenActions = onOpenActions,
            )
        } else {
            downloadsShowContent(
                unavailableIds = unavailableIds,
                episodes = scopedItems.sortedForSeriesDownloads(),
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                onPlay = onPlay,
                onToggle = onToggle,
                onOpenActions = onOpenActions,
            )
        }
    }

    val actionsItem = actionsItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    DownloadActionSheet(
        item = actionsItem,
        watchStatus = actionsItem?.let(watchStatusOf) ?: DownloadWatchStatus(),
        onDismiss = { actionsItemId = null },
        onPlay = { actionsItem?.let(onPlay) },
        onToggleTransfer = { actionsItem?.let(onToggle) },
        onOpenDetails = { actionsItem?.let(onOpenDetails) },
        onChooseSource = {
            actionsItemId = null
            actionsItem?.let(onChooseSource)
        },
        onDelete = { deleteItemId = actionsItem?.id },
    )

    val deleteItem = deleteItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    if (deleteItem != null) {
        DeleteDownloadDialog(
            item = deleteItem,
            onConfirm = {
                DownloadsRepository.cancelDownload(deleteItem.id)
                deleteItemId = null
            },
            onDismiss = { deleteItemId = null },
        )
    }
}

@Composable
private fun DownloadQueueHeader(pending: List<DownloadItem>, speeds: Map<String, Long>) {
    val policy by PlaybackHttpPolicy.state.collectAsStateWithLifecycle()
    val pause = pending.any { it.status == DownloadStatus.Downloading }
    val ids = pending.queueActionIds(pause, policy.mode == PlaybackHttpMode.AlwaysAllow)
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
        SectionHeader(
            title = stringResource(if (pause) Res.string.downloads_section_active else Res.string.downloads_section_pending),
            actionText = if (ids.size > 1) stringResource(
                if (pause) Res.string.downloads_pause_selection else Res.string.downloads_resume_selection,
                ids.size,
            ) else null,
            onAction = {
                // Recheck state at tap time. Never turn a paused batch into a
                // retry of failed downloads or include newly arriving items.
                val current = DownloadsRepository.uiState.value.items
                val eligible = current.queueActionIds(pause, PlaybackHttpPolicy.state.value.mode == PlaybackHttpMode.AlwaysAllow).toSet()
                ids.filter { it in eligible }.forEach { id ->
                    if (pause) DownloadsRepository.pauseDownload(id) else DownloadsRepository.resumeDownload(id)
                }
            },
        )
        DownloadQueueOverview(pending, speeds)
    }
}

private fun LazyListScope.downloadsRootContent(
    items: List<DownloadItem>,
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    onPlay: (DownloadItem) -> Unit,
    onOpenShow: (DownloadItem) -> Unit,
    onToggle: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
) {
    if (items.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(
                title = stringResource(Res.string.downloads_empty_title),
                message = stringResource(Res.string.downloads_empty_message),
            )
        }
        return
    }

    val activeItems = items.filter { it.status != DownloadStatus.Completed }
    val entries = items.downloadedEntries()

    item(key = "summary") {
        val titleCount = items.distinctBy { it.parentMetaId }.size
        SummaryText(
            listOf(
                pluralStringResource(Res.plurals.downloads_titles, titleCount, titleCount),
                formatBytes(items.sumOf { it.sizeOnDiskBytes }),
            ),
        )
    }

    if (activeItems.isNotEmpty()) {
        item(key = "active_header") { DownloadQueueHeader(activeItems, speeds) }
        items(items = activeItems, key = { it.id }) { item ->
            ActiveDownloadRow(
                item = item,
                speedBytesPerSecond = speeds[item.id],
                inShowPage = false,
                onToggle = { onToggle(item) },
                onOpenActions = { onOpenActions(item) },
            )
        }
    }

    if (entries.isNotEmpty()) {
        item(key = "downloaded_header") {
            SectionHeader(title = stringResource(Res.string.downloads_section_downloaded))
        }
        items(items = entries, key = { it.key }) { entry ->
            when (entry) {
                is DownloadedEntry.Movie -> DownloadedMovieRow(
                    item = entry.item,
                    watchStatus = watchStatusOf(entry.item),
                    onPlay = { onPlay(entry.item) },
                    onOpenActions = { onOpenActions(entry.item) },
                )
                is DownloadedEntry.Show -> DownloadedShowRow(
                    cover = entry.episodes.first(),
                    episodeCount = entry.episodes.size,
                    sizeBytes = entry.episodes.sumOf { it.sizeOnDiskBytes },
                    downloadingCount = entry.downloadingCount,
                    watchedCount = entry.episodes.count { watchStatusOf(it).isWatched },
                    onOpen = { onOpenShow(entry.episodes.first()) },
                )
            }
        }
    }
}

private fun LazyListScope.downloadsShowContent(
    unavailableIds: Set<String>,
    episodes: List<DownloadItem>,
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    onPlay: (DownloadItem) -> Unit,
    onToggle: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
) {
    if (episodes.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(title = stringResource(Res.string.downloads_empty_title))
        }
        return
    }

    item(key = "summary") {
        val saved = episodes.filter { it.isPlayable }.distinctBy { it.logicalContentKey }
        val statuses = remember(saved, watchStatusOf) { saved.associate { it.id to watchStatusOf(it) } }
        val suggestion = remember(saved, statuses, unavailableIds) {
            saved.offlineSuggestion(statuses, unavailableIds)
        }
        val watchedCount = statuses.values.count { it.isWatched }
        val episodeCount = episodes.distinctBy { it.logicalContentKey }.size
        Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12)) {
            SummaryText(
                listOfNotNull(
                    pluralStringResource(Res.plurals.downloads_episodes, episodeCount, episodeCount),
                    formatBytes(episodes.sumOf { it.sizeOnDiskBytes }),
                    stringResource(Res.string.downloads_watched_count, watchedCount).takeIf { watchedCount > 0 },
                ),
            )
            if (suggestion != null) {
                val resume = statuses.getValue(suggestion.id).canResume
                NuvioPrimaryButton(
                    text = stringResource(
                        if (resume) Res.string.downloads_continue_episode else Res.string.downloads_play_episode,
                        suggestion.episodeCode().orEmpty(),
                    ),
                    onClick = { onPlay(suggestion) },
                )
            }
        }
    }

    episodes
        .groupBy { it.seasonNumber ?: 0 }
        .toList()
        .sortedBy { (season, _) -> season }
        .forEach { (season, seasonEpisodes) ->
            item(key = "season_$season") {
                val saved = seasonEpisodes.filter { it.isPlayable && it.id !in unavailableIds }.distinctBy { it.logicalContentKey }
                val watched = saved.count { watchStatusOf(it).isWatched }
                val gaps = remember(saved) { saved.missingSavedEpisodeRanges() }
                SectionHeader(
                    title = if (season == 0) {
                        stringResource(Res.string.episodes_specials)
                    } else {
                        stringResource(Res.string.episodes_season, season)
                    },
                    detail = listOf(
                        if (saved.isEmpty()) {
                            val count = seasonEpisodes.distinctBy { it.logicalContentKey }.size
                            pluralStringResource(Res.plurals.downloads_episodes, count, count)
                        } else {
                            stringResource(Res.string.downloads_season_progress, watched, saved.size)
                        },
                        formatBytes(seasonEpisodes.sumOf { it.sizeOnDiskBytes }),
                    ).joinToString(DownloadTextSeparator),
                )
                if (gaps.isNotEmpty()) {
                    Text(
                        text = stringResource(Res.string.downloads_gaps, gaps.episodeGapLabel()),
                        style = MaterialTheme.nuvioTypeScale.bodySm,
                        color = MaterialTheme.nuvio.colors.textSecondary,
                    )
                }
            }
            items(items = seasonEpisodes, key = { it.id }) { item ->
                if (item.status == DownloadStatus.Completed) {
                    DownloadedEpisodeRow(
                        item = item,
                        watchStatus = watchStatusOf(item),
                        onPlay = { onPlay(item) },
                        onOpenActions = { onOpenActions(item) },
                    )
                } else {
                    ActiveDownloadRow(
                        item = item,
                        speedBytesPerSecond = speeds[item.id],
                        inShowPage = true,
                        onToggle = { onToggle(item) },
                        onOpenActions = { onOpenActions(item) },
                    )
                }
            }
        }
}

@Composable
private fun SummaryText(parts: List<String>) {
    Text(
        text = parts.joinToString(DownloadTextSeparator),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.nuvio.colors.textSecondary,
    )
}

@Composable
private fun SectionHeader(
    title: String,
    detail: String? = null,
    actionText: String? = null,
    onAction: () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTokens.Space.s8),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NuvioSectionLabel(text = title)
        when {
            actionText != null -> NuvioActionLabel(text = actionText, onClick = onAction)
            detail != null -> Text(
                text = detail,
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = MaterialTheme.nuvio.colors.textMuted,
            )
        }
    }
}

@Composable
private fun DownloadsEmptyState(
    title: String,
    message: String? = null,
) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTokens.Space.s24, vertical = NuvioTokens.Space.s64),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
    ) {
        Box(
            modifier = Modifier
                .padding(bottom = NuvioTokens.Space.s8)
                .size(NuvioTokens.Space.s64)
                .clip(tokens.shapes.avatar)
                .background(tokens.colors.surfaceCard),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null,
                tint = tokens.colors.textMuted,
                modifier = Modifier.size(NuvioTokens.Icon.xl),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = tokens.colors.textPrimary,
            textAlign = TextAlign.Center,
        )
        if (message != null) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DeleteDownloadDialog(
    item: DownloadItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val name = listOfNotNull(item.title, item.episodeCode()).joinToString(" ")
    val sizeBytes = item.sizeOnDiskBytes
    NuvioStatusModal(
        title = stringResource(Res.string.downloads_delete_title, name),
        message = if (sizeBytes > 0L) {
            stringResource(Res.string.downloads_delete_message, formatBytes(sizeBytes))
        } else {
            stringResource(Res.string.action_delete_confirm_message)
        },
        isVisible = true,
        destructive = true,
        confirmText = stringResource(Res.string.action_delete),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

private sealed interface DownloadedEntry {
    val key: String
    val addedAtEpochMs: Long

    data class Movie(val item: DownloadItem) : DownloadedEntry {
        override val key: String get() = item.id
        override val addedAtEpochMs: Long get() = item.createdAtEpochMs
    }

    data class Show(
        val episodes: List<DownloadItem>,
        val downloadingCount: Int,
    ) : DownloadedEntry {
        override val key: String get() = "show:${episodes.first().parentMetaId}"
        override val addedAtEpochMs: Long get() = episodes.maxOf { it.createdAtEpochMs }
    }
}

private fun List<DownloadItem>.downloadedEntries(): List<DownloadedEntry> {
    val completed = filter { it.status == DownloadStatus.Completed }
    val downloadingByShow = downloadingByShow()
    val movies = completed
        .filterNot { it.isEpisode }
        .map { DownloadedEntry.Movie(it) }
    val shows = completed
        .filter { it.isEpisode }
        .groupBy { it.parentMetaId }
        .map { (showId, episodes) ->
            DownloadedEntry.Show(
                episodes = episodes.sortedForSeriesDownloads(),
                downloadingCount = downloadingByShow[showId] ?: 0,
            )
        }
    return (movies + shows).sortedByDescending { it.addedAtEpochMs }
}

private fun DownloadItem.toggleTransfer() {
    when (status) {
        DownloadStatus.Downloading -> DownloadsRepository.pauseDownload(id)
        DownloadStatus.Paused -> DownloadsRepository.resumeDownload(id)
        DownloadStatus.Failed -> DownloadsRepository.retryDownload(id)
        DownloadStatus.Completed -> Unit
    }
}
