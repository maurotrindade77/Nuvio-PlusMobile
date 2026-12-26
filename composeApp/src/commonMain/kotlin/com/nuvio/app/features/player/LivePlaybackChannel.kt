package com.nuvio.app.features.player

import androidx.compose.runtime.staticCompositionLocalOf

/** The identity is local to a screen and survives confirmed source changes for the same channel. */
internal class LivePlaybackChannel(val profileId: Int, val usage: com.nuvio.app.PlaybackUsage? = null) {
    var capture: (() -> LiveHandoff?)? = null
    var pending: LiveHandoff? = null
    val traceId = kotlin.random.Random.nextLong().toULong().toString(16)
}

internal val LocalOpeningAllowed = staticCompositionLocalOf<() -> Boolean> { { false } }

internal val LocalLivePlaybackChannel = staticCompositionLocalOf<LivePlaybackChannel?> { null }

internal expect fun finishLivePlaybackChannel(channel: LivePlaybackChannel)
