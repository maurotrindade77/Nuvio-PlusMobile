package com.nuvio.app.features.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/** The identity is local to a screen and survives confirmed source changes for the same channel. */
internal class LivePlaybackChannel(val profileId: Int, val usage: com.nuvio.app.PlaybackUsage? = null) {
    val journal = com.nuvio.app.mobilePlayback?.startLog(profileId, usage)
    var capture: (() -> LiveHandoff?)? = null
    var pending: LiveHandoff? = null
    private var option: LiveSourceReturn? = null
    var notice by mutableStateOf<LiveSourceReturn?>(null)

    fun beginSwitch(transfer: LiveHandoff?, previous: LiveSourceReturn?) {
        notice = null
        pending = transfer
        option = previous
    }

    fun finishSwitch(transfer: LiveHandoff, verified: Boolean) {
        if (pending !== transfer) return
        pending = null
        if (!verified) notice = option
        option = null
    }

    val traceId = kotlin.random.Random.nextLong().toULong().toString(16)
}

internal val LocalOpeningAllowed = staticCompositionLocalOf<() -> Boolean> { { false } }

internal val LocalLivePlaybackChannel = staticCompositionLocalOf<LivePlaybackChannel?> { null }

internal expect fun finishLivePlaybackChannel(channel: LivePlaybackChannel)

/** Scope one journal to a single viewing, across retries and engine switches. */
internal interface PlaybackJournal {
    fun observe(snapshot: PlayerPlaybackSnapshot, generation: Any)
    fun tracks(audio: Int, selectedAudio: Int, subtitles: Int, selectedSubtitles: Int)
    suspend fun mark(): Boolean
    fun close()
}
