package com.nuvio.app.features.streams

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.player.stablePlayerKeys

/** Store identities only. Removed entries disappear, current actions always use fresh objects. */
internal fun <T> preserveDisplayedOrder(previous: List<String>, current: List<T>, id: (T) -> String): List<T> {
    val ranks = previous.withIndex().associate { it.value to it.index }
    return current.sortedBy { ranks[id(it)] ?: Int.MAX_VALUE }
}

@Composable
internal fun rememberSourceOrder(
    listState: LazyListState, request: String?, provider: String?, filter: LocalStreamFilter,
    groups: List<AddonStreamGroup>,
): List<AddonStreamGroup> {
    var scrolling by remember(request, provider, filter) { mutableStateOf(false) }
    var order by remember(request, provider, filter) { mutableStateOf(emptyList<String>()) }
    var rows by remember(request, provider, filter) { mutableStateOf(emptyMap<String, List<String>>()) }
    LaunchedEffect(listState, request, provider, filter) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) scrolling = true
        }
    }
    val visible = remember(groups, scrolling, order, rows) {
        if (!scrolling) groups else preserveDisplayedOrder(order, groups) { it.addonId }.map { group ->
            val keys = group.streams.stablePlayerKeys()
            val indices = preserveDisplayedOrder(rows[group.addonId].orEmpty(), keys.indices.toList()) { keys[it] }
            group.copy(streams = indices.map { group.streams[it] })
        }
    }
    // Loading placeholders have no stable position until they have visible results.
    SideEffect {
        if (scrolling) {
            val shown = visible.filter { it.streams.isNotEmpty() }
            order = shown.map { it.addonId }
            rows = shown.associate { it.addonId to it.streams.stablePlayerKeys() }
        }
    }
    return visible
}
