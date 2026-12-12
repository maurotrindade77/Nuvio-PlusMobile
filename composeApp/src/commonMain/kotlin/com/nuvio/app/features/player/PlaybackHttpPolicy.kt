package com.nuvio.app.features.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Installed only for the source resolver's native fetch, never the settings runtime. */
internal class PlaybackSourceRequest(val policy: PlaybackHttpConfiguration) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<PlaybackSourceRequest>
}

internal enum class PlaybackHttpMode { Block, Ask, AlwaysAllow }

internal data class PlaybackHttpConfiguration(
    val mode: PlaybackHttpMode = PlaybackHttpMode.Ask,
    val revision: Long = 0L,
)

internal class PlaybackHttpPreference {
    private val mutex = Mutex()
    private val effective = MutableStateFlow(PlaybackHttpConfiguration())
    val state = effective.asStateFlow()
    private var write: (String) -> Boolean = { false }

    fun initialize(saved: String?, defaultMode: PlaybackHttpMode = PlaybackHttpMode.Ask, persist: (String) -> Boolean) {
        write = persist
        val mode = PlaybackHttpMode.entries.firstOrNull { it.name == saved } ?: defaultMode
        if (mode != effective.value.mode) setMode(mode)
    }

    suspend fun save(mode: PlaybackHttpMode): Boolean = mutex.withLock {
        if (mode == effective.value.mode) return@withLock true
        if (!runCatching { write(mode.name) }.getOrDefault(false)) return@withLock false
        setMode(mode)
        true
    }

    private fun setMode(mode: PlaybackHttpMode) {
        effective.value = PlaybackHttpConfiguration(mode, effective.value.revision + 1)
    }
}

internal val PlaybackHttpPolicy = PlaybackHttpPreference()
