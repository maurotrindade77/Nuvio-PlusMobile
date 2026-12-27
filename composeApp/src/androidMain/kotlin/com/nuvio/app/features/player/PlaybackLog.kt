package com.nuvio.app.features.player

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Keep this schema closed. The only link to Usage is a random visit id, never a media id.
@Serializable
internal data class LogSample(
    val at: Long, val attempt: Int, val state: String, val position: Long, val ahead: Long?,
    val video: Int?, val audio: Int?, val bytes: Long?, val audioPts: Long? = null,
    val estimatedFrame: Int? = null,
)

@Serializable
internal data class LogFact(
    val at: Long, val attempt: Int, val event: PlaybackTraceEvent? = null,
    val status: Int? = null, val resource: String? = null, val mark: Boolean = false, val failed: Boolean = false,
    val live: LiveTraceEvent? = null, val detail: Int? = null, val ahead: Long? = null,
) {
    val critical get() = mark || failed || event == PlaybackTraceEvent.ERROR || event == PlaybackTraceEvent.RECOVERY ||
        event == PlaybackTraceEvent.DNS_FAILURE || event == PlaybackTraceEvent.SOURCE_CONFIRMED ||
        (status ?: 0) >= 400
}

@Serializable
internal data class LogSwitch(
    val basis: SceneBasis, val offset: Long, val decisionMs: Long, val requested: Long?,
    val target: Long?, val margin: Long?, val jointMs: Long? = null,
)

@Serializable
internal data class LogAttempt(
    val id: Int, val engine: String, val protocol: String, val start: Long,
    val cloudflare: Boolean, val transport: Int,
    var elapsed: Long = 0, var observed: String? = null, var lookupMs: Long? = null,
    var firstFrame: Long? = null, var responses: Int = 0, var misses: Int = 0,
    var redirects: Int = 0, var failures: Int = 0, var cancelled: Int = 0,
    var errors: Int = 0, var seeks: Int = 0, var waits: Int = 0,
    var width: Int? = null, var height: Int? = null, var software: Boolean? = null,
    var dropped: Int? = null, var mime: String? = null, var decoder: String? = null,
    var audio: Int? = null, var selectedAudio: Int? = null,
    var subtitles: Int? = null, var selectedSubtitles: Int? = null,
    var transfer: LogSwitch? = null,
    var hevc: HevcReport? = null,
)

@Serializable
internal data class LogTotals(
    var preparations: Int = 0, var marks: Int = 0, var changes: Int = 0, var recoveries: Int = 0,
    var buffers: Int = 0, var waited: Long = 0, var played: Long = 0,
    var responses: Int = 0, var misses: Int = 0, var redirects: Int = 0, var errors: Int = 0,
    var failures: Int = 0, var cancelled: Int = 0,
)

@Serializable
internal data class PlaybackLog(
    val id: String, val visit: String?, val version: String, val started: Long, val kind: String,
    val duration: Long, val received: Long?, val closed: Boolean, val contextPending: Boolean,
    val totals: LogTotals, val attempts: List<LogAttempt>, val facts: List<LogFact>,
    val samples: List<LogSample>, val omitted: Int, val sequence: Long,
)

internal object PlaybackLogHistory {
    const val TTL = 7 * 86_400_000L
    const val MAX_BYTES = 256 * 1024
    private val codec = Json { ignoreUnknownKeys = true }

    fun read(raw: ByteArray?, now: Long): List<PlaybackLog> {
        if (raw == null || raw.size > MAX_BYTES) return emptyList()
        return runCatching { codec.decodeFromString<List<PlaybackLog>>(raw.decodeToString()) }
            .getOrDefault(emptyList()).filter { now - it.started in 0 until TTL }.take(5)
    }

    fun updated(previous: List<PlaybackLog>, record: PlaybackLog, now: Long): ByteArray? {
        if (now - record.started !in 0 until TTL ||
            previous.any { it.id == record.id && (it.sequence >= record.sequence || it.closed) }) return null
        val records = (listOf(record) + previous.filter { it.id != record.id && now - it.started in 0 until TTL })
            .sortedByDescending { it.started }.take(5).toMutableList()
        if (record !in records) return null
        while (records.isNotEmpty()) {
            val encoded = codec.encodeToString(records).encodeToByteArray()
            if (encoded.size <= MAX_BYTES) return encoded
            if (records.removeAt(records.lastIndex).id == record.id) return null
        }
        return null
    }
}

/** Separate rings for one-second context and exceptional events. A burst of HTTP
 * callbacks cannot overwrite the pre-incident sample window. */
internal class PlaybackContext {
    private val before = ArrayDeque<LogSample>()
    private val saved = ArrayDeque<LogSample>()
    private val events = ArrayDeque<LogFact>()
    private val highlights = ArrayDeque<Long>()
    var until = -1L
        private set
    var omitted = 0
        private set
    fun events() = events.toList()
    fun samples() = saved.toList()

    fun event(row: LogFact, incident: Boolean = false) {
        if (events.size == 96) {
            val i = events.indexOfFirst { !it.critical }.takeIf { it >= 0 }
                ?: events.indexOfFirst { !it.mark }
            events.removeAt(i.coerceAtLeast(0))
            omitted++
        }
        events.addLast(row)
        if (row.critical) {
            if (highlights.size == 8) highlights.removeFirst()
            highlights.addLast(row.at)
        }
        if (incident) {
            before.filter { row.at - it.at in 0..30_000L }.forEach(::keep)
            until = maxOf(until, row.at + 30_000L)
        }
    }

    private fun keep(sample: LogSample) {
        if (sample.at <= (saved.lastOrNull()?.at ?: -1L)) return
        if (saved.size == 128) {
            // Protect the closest samples on both sides of recent failures and recoveries.
            val index = saved.indexOfFirst { sample ->
                highlights.none { at -> sample.at - at in -2_000L..2_000L }
            }
            saved.removeAt(index.coerceAtLeast(0))
            omitted++
        }
        saved.addLast(sample)
    }

    fun sample(row: LogSample, duringWait: Boolean = false) {
        while (before.isNotEmpty() && (before.size >= 34 || row.at - before.first().at > 30_000)) before.removeFirst()
        before.addLast(row)
        if (row.at <= until || duringWait) keep(row)
    }
}
