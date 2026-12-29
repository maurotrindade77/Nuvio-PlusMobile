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
internal enum class MetadataOutcome {
    Complete, Partial, Recovered, NoProvider, Timeout, Unauthorized, Limited, Unavailable, Invalid, Network
}

internal data class AddonStats(
    val sent: Long = 0, val avoided: Long = 0, val cancelled: Long = 0, val deferred: Long = 0,
    val streamRequests: Long = 0, val repeated: Long = 0, val resumed: Long = 0,
)

internal data class MetadataSample(val outcome: MetadataOutcome, val elapsedMs: Long, val episodes: Int)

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
    private val counts = MutableStateFlow(AddonStats())
    val addonStats = counts.asStateFlow()
    private val results = MutableStateFlow<List<MetadataSample>>(emptyList())
    val metadata = results.asStateFlow()

    // Bounded, non-persistent fingerprints. Only aggregate counts leave this object.
    private val lastRequests = linkedMapOf<Long, TimeMark>()

    fun sent(streamKey: Long? = null) = synchronized(lock) {
        val old = counts.value
        if (streamKey == null) {
            counts.value = old.copy(sent = old.sent + 1)
        } else {
            val previous = lastRequests.remove(streamKey)
            val repeated = previous != null && previous.elapsedNow().inWholeMilliseconds < 5_000L
            lastRequests[streamKey] = TimeSource.Monotonic.markNow()
            if (lastRequests.size > 128) lastRequests.remove(lastRequests.keys.first())
            counts.value = old.copy(
                sent = old.sent + 1,
                streamRequests = old.streamRequests + 1,
                repeated = old.repeated + if (repeated) 1 else 0,
            )
        }
    }

    fun resumed(delivered: Int) = synchronized(lock) {
        val old = counts.value
        counts.value = old.copy(resumed = old.resumed + 1, avoided = old.avoided + delivered)
    }

    fun avoided(number: Int = 1) = synchronized(lock) {
        counts.value = counts.value.copy(avoided = counts.value.avoided + number)
    }
    fun cancelled() = synchronized(lock) { counts.value = counts.value.copy(cancelled = counts.value.cancelled + 1) }
    fun deferred() = synchronized(lock) { counts.value = counts.value.copy(deferred = counts.value.deferred + 1) }
    fun metadata(timer: Timer, outcome: MetadataOutcome, episodes: Int = 0) = synchronized(lock) {
        if (timer.generation == generation) {
            results.value = listOf(MetadataSample(outcome, timer.elapsedMs(), episodes)) + results.value.take(19)
        }
    }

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
        lastRequests.clear()
        counts.value = AddonStats()
        results.value = emptyList()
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
