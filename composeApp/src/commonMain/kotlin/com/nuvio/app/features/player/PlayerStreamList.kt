package com.nuvio.app.features.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.interaction.DragInteraction
import com.nuvio.app.features.streams.rememberSourceOrder
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.streams.LocalStreamSizeLabelFormat
import com.nuvio.app.features.streams.LocalStreamFilterBar
import com.nuvio.app.features.streams.LocalStreamFilter
import com.nuvio.app.features.streams.filterValues
import com.nuvio.app.features.streams.rememberLocalStreamFilter
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamCard
import com.nuvio.app.features.streams.StreamCardSkeleton
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.streams.isSelectableForPlayback
import com.nuvio.app.features.streams.rememberStreamSizeLabelFormat
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_no_streams_found
import nuvio.composeapp.generated.resources.stream_filter_no_matches
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PlayerStreamList(
    streamsUiState: StreamsUiState,
    onStreamSelected: (StreamItem) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(
        start = 8.dp,
        top = 14.dp,
        end = 8.dp,
        bottom = 8.dp,
    ),
    currentStream: PlayerCurrentStream? = null,
    currentLabel: String? = null,
) {
    val debridSettings by remember {
        DebridSettingsRepository.ensureLoaded()
        DebridSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val streamBadgeSettings by remember {
        StreamBadgeSettingsRepository.ensureLoaded()
        StreamBadgeSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val (filter, setFilter) = rememberLocalStreamFilter(streamsUiState.requestToken)
    val visibleGroups = streamsUiState.filteredGroups
    val listState = rememberLazyListState()
    val displayGroups = rememberSourceOrder(
        listState, streamsUiState.requestToken, streamsUiState.selectedFilter, filter, streamsUiState.groups,
    )
    val all = remember(displayGroups) {
        displayGroups.flatMap { group -> group.streams.map { group.addonId to it } }
    }
    val stableKeys = remember(all) { all.map { it.second }.stablePlayerKeys() }
    val activeIndex = remember(all, currentStream) { all.map { it.second }.currentPlayerStreamIndex(currentStream) }
    val visible = remember(all, streamsUiState.selectedFilter, filter) {
        all.indices.filter { index ->
            val (addon, stream) = all[index]
            (streamsUiState.selectedFilter == null || streamsUiState.selectedFilter == addon) &&
                filter.matches(stream.filterValues())
        }
    }
    var userScrolledList by remember(streamsUiState.requestToken) { mutableStateOf(false) }
    var scrolledToCurrent by remember(streamsUiState.requestToken) { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) userScrolledList = true
        }
    }
    // As on TV, picking another addon filter starts at the top of its results.
    var shownFilter by remember { mutableStateOf(streamsUiState.selectedFilter) }
    LaunchedEffect(streamsUiState.selectedFilter) {
        if (streamsUiState.selectedFilter == shownFilter) return@LaunchedEffect
        shownFilter = streamsUiState.selectedFilter
        scrolledToCurrent = true
        listState.scrollToItem(0)
    }

    when {
        !streamsUiState.hasAnyStreams && filter == LocalStreamFilter() && streamsUiState.isAnyLoading -> {
            Column(
                modifier = modifier.padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                repeat(4) {
                    StreamCardSkeleton()
                }
            }
        }

        !streamsUiState.hasAnyStreams && filter == LocalStreamFilter() -> {
            val error = visibleGroups.firstOrNull { it.error != null }?.error
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = error ?: stringResource(Res.string.compose_player_no_streams_found),
                    color = Color.White.copy(alpha = if (error == null) 0.7f else 0.85f),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }

        else -> {
            val currentStreamIndex = visible.indexOf(activeIndex)
            // The list opens on the stream playing now. Results keep arriving, so it may show up
            // after others; it is scrolled to then, unless the user has scrolled already.
            LaunchedEffect(currentStreamIndex) {
                if (currentStreamIndex < 0 || scrolledToCurrent || userScrolledList) return@LaunchedEffect
                scrolledToCurrent = true
                listState.scrollToItem(currentStreamIndex + 1)
            }
            val hiddenCurrent = activeIndex >= 0 && currentStreamIndex < 0 && currentLabel != null
            val formatStreamSize = rememberStreamSizeLabelFormat()
            CompositionLocalProvider(LocalStreamSizeLabelFormat provides formatStreamSize) {
            LazyColumn(
                state = listState,
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = contentPadding,
            ) {
                item(key = "local_filters") { LocalStreamFilterBar(visibleGroups, filter, setFilter) }
                if (hiddenCurrent) {
                    item(key = "playing_hidden") {
                        Text("$currentLabel · ${all[activeIndex].second.streamLabel}", color = Color.White)
                    }
                }
                if (visible.isEmpty()) {
                    item { Text(stringResource(Res.string.stream_filter_no_matches), color = Color.White) }
                }
                itemsIndexed(
                    items = visible,
                    key = { _, index -> stableKeys[index] },
                ) { _, index ->
                    val stream = all[index].second
                    StreamCard(
                        stream = stream,
                        enabled = stream.isSelectableForPlayback(debridSettings.canResolvePlayableLinks),
                        appendInstantServiceToDefaultName = debridSettings.canResolvePlayableLinks &&
                            !debridSettings.hasCustomStreamFormatting,
                        showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                        showAddonLogo = streamBadgeSettings.showAddonLogo,
                        badgePlacement = streamBadgeSettings.badgePlacement,
                        isCurrent = index == activeIndex,
                        currentLabel = currentLabel,
                        onClick = { onStreamSelected(stream) },
                    )
                }
                if (streamsUiState.isAnyLoading) {
                    item {
                        StreamCardSkeleton()
                    }
                }
            }
            }
        }
    }
}
