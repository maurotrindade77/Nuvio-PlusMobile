package com.nuvio.app.core.sync

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal enum class ContentOperation { Home, Profile, Activity, Watch, Library, Panel }

internal data class ContentTiming(
    val operation: ContentOperation,
    val elapsedMs: Long,
    val failures: Int,
    val firstRowMs: Long? = null,
    val reads: Int = 0,
    val reused: Int = 0,
)

internal data class ServerWait(
    val number: Int,
    val homePeakMs: Long = 0,
    val networkPeakMs: Long = 0,
    val networkSamples: Int = 0,
)

/** Numeric, in-memory samples only. Reset invalidates timers owned by the previous session. */
internal object ContentDiagnostics {
    class Timer(val generation: Long, private val mark: TimeMark) {
        fun elapsedMs() = mark.elapsedNow().inWholeMilliseconds
    }

    private val lock = SynchronizedObject()
    private var generation = 0L
    private val history = MutableStateFlow<List<ContentTiming>>(emptyList())
    val recent = history.asStateFlow()

    // Only this bounded map knows the origin. Expose an ordinal to the UI.
    private val servers = linkedMapOf<String, ServerWait>()
    private val waits = MutableStateFlow<List<ServerWait>>(emptyList())
    val serverWaits = waits.asStateFlow()
    private var nextServer = 1

    fun queue(timer: Timer, origin: String, waitMs: Long, transport: Boolean) = synchronized(lock) {
        if (timer.generation != generation) return@synchronized
        val previous = servers.remove(origin) ?: ServerWait(nextServer++)
        servers[origin] = if (transport) previous.copy(
            networkPeakMs = maxOf(previous.networkPeakMs, waitMs),
            networkSamples = previous.networkSamples + 1,
        ) else previous.copy(homePeakMs = maxOf(previous.homePeakMs, waitMs))
        if (servers.size > 20) servers.remove(servers.keys.first())
        waits.value = servers.values.toList().asReversed()
    }

    fun start() = synchronized(lock) { Timer(generation, TimeSource.Monotonic.markNow()) }

    fun clear() = synchronized(lock) {
        generation++
        history.value = emptyList()
        servers.clear()
        nextServer = 1
        waits.value = emptyList()
    }

    fun sync(timer: Timer, operation: ContentOperation, failures: Int) =
        record(timer, ContentTiming(operation, timer.elapsedMs(), failures))

    fun home(timer: Timer, firstRowMs: Long?, reads: Int, reused: Int, failures: Int) =
        record(timer, ContentTiming(ContentOperation.Home, timer.elapsedMs(), failures, firstRowMs, reads, reused))

    private fun record(timer: Timer, sample: ContentTiming) = synchronized(lock) {
        if (timer.generation == generation) history.value = listOf(sample) + history.value.take(19)
    }
}
