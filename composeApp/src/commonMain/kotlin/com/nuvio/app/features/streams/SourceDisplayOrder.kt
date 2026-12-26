package com.nuvio.app.features.streams

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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

internal val LocalSourceTouchExploration = staticCompositionLocalOf { false }

internal class SourceNavigation {
    var started by mutableStateOf(false)
        private set

    fun begin() { started = true }

    // Listen without consuming a key or a press. A late batch must not move
    // the row between down and up, even when no drag was detected.
    val list = Modifier.onPreviewKeyEvent {
        begin()
        false
    }.pointerInput(this) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            begin()
        }
    }
    val row = Modifier.onFocusChanged { if (it.hasFocus) begin() }
}

@Composable
internal fun rememberSourceNavigation(
    request: String?, provider: String?, filter: LocalStreamFilter,
): SourceNavigation {
    val exploration = LocalSourceTouchExploration.current
    return remember(request, provider, filter, exploration) {
        SourceNavigation().apply { if (exploration) begin() }
    }
}

@Composable
internal fun rememberSourceOrder(
    listState: LazyListState, navigation: SourceNavigation, groups: List<AddonStreamGroup>,
): List<AddonStreamGroup> {
    val scrolling = navigation.started
    var order by remember(navigation) { mutableStateOf(emptyList<String>()) }
    var rows by remember(navigation) { mutableStateOf(emptyMap<String, List<String>>()) }
    LaunchedEffect(listState, navigation) {
        snapshotFlow { listState.isScrollInProgress }.collect { if (it) navigation.begin() }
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
        val shown = visible.filter { it.streams.isNotEmpty() }
        order = shown.map { it.addonId }
        rows = shown.associate { it.addonId to it.streams.stablePlayerKeys() }
    }
    return visible
}
