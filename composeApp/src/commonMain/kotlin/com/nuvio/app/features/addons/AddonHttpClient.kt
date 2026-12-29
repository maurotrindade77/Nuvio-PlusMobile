package com.nuvio.app.features.addons

import com.nuvio.app.core.sync.ContentDiagnostics
import com.nuvio.app.features.player.PlaybackHttpConfiguration
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Share only outstanding reads. Cancel transport when the last interested screen leaves. */
internal class AddonReads(private val read: suspend (String, Boolean) -> String) {
    private data class Key(val generation: Long, val profile: Int, val url: String, val refresh: Boolean, val permit: Any?)
    private class Entry(val response: Deferred<String>, var readers: Int = 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val pending = mutableMapOf<Key, Entry>()

    private val generation = atomic(0L)

    // Account changes can reuse a profile index. Retire the old keys synchronously,
    // even if their last readers have not finished asynchronous cancellation yet.
    fun invalidate() {
        generation.incrementAndGet()
    }

    suspend fun get(profile: Int, url: String, refresh: Boolean, access: AddonAccess? = null): String {
        val context = currentCoroutineContext()
        val key = Key(generation.value, profile, url, refresh, access?.permit)
        val entry = mutex.withLock {
            context.ensureActive()
            val value = pending[key]?.takeUnless { it.response.isCompleted }
                ?: Entry(scope.async(start = CoroutineStart.LAZY) {
                    if (access == null) read(url, refresh)
                    else withContext(access) {
                        if (!access.allowed()) {
                            ContentDiagnostics.cancelled()
                            throw IllegalStateException("Add-on disabled")
                        }
                        read(url, refresh)
                    }
                }).also { pending[key] = it }
            if (value.readers > 0) ContentDiagnostics.avoided()
            value.readers++
            value
        }
        try {
            return entry.response.await()
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (--entry.readers == 0) {
                        if (pending[key] === entry) pending.remove(key)
                        entry.response.cancel()
                    }
                }
            }
        }
    }
}

private val installedReads = AddonReads(::readInstalledAddon)
internal fun invalidateInstalledReads() = installedReads.invalidate()

internal suspend fun fetchAddonResponseText(url: String, forceRefresh: Boolean = false): String =
    installedReads.get(
        ProfileRepository.activeProfileId, url, forceRefresh,
        currentCoroutineContext()[AddonAccess] ?: AddonAccess.forRequest(url),
    )

internal expect suspend fun readInstalledAddon(url: String, forceRefresh: Boolean): String

/** Only installed stream lookups use playback HTTP rules. */
internal expect suspend fun fetchPlaybackAddonStreamsResponse(
    url: String,
    forceRefresh: Boolean,
    configuration: PlaybackHttpConfiguration,
): String

/** Shared only by the lookups of a single, still running stream search. */
internal class StreamDemand {
    val supported = atomic(false)
    val paused = MutableStateFlow(false)

    suspend fun awaitReader() {
        if (paused.value) paused.first { !it }
    }
}

/** Private to one stream lookup. Platforms without HTTP freshness information opt out. */
internal class StreamFreshness(val demand: StreamDemand? = null) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<StreamFreshness>
    var freshUntilMs = 0L
}
