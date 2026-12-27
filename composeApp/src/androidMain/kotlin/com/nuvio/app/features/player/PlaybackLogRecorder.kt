package com.nuvio.app.features.player

import android.os.SystemClock
import com.nuvio.app.MobileUsage
import com.nuvio.app.PlaybackClock
import com.nuvio.app.Visit
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.network.AppDns
import java.util.UUID
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred

/** Bounded, monotonic session timeline. Never append arbitrary strings from a player or request. */
internal class PlaybackLogRecorder(
    item: Visit?,
    private val received: (() -> Long)?,
    private val worker: ScheduledExecutorService,
    private val valid: () -> Boolean,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val write: (PlaybackLog) -> Boolean,
) : PlaybackJournal {
    private val id = UUID.randomUUID().toString()
    private val visit = item?.session?.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }
    private var kind = when (item?.kind) {
        "Canais" -> "LIVE"
        "Episódios" -> "EPISODE"
        "Filmes" -> "MOVIE"
        else -> "MEDIA"
    }
    private val started = System.currentTimeMillis()
    private val origin = clock()
    private val baseline = received?.invoke() ?: 0
    private fun bytes() = received?.invoke()?.minus(baseline)?.coerceAtLeast(0)
    private fun now() = (clock() - origin).coerceAtLeast(0)
    private val totals = LogTotals()
    private var progress = PlaybackClock()
    private var lastOutput: PlayerPlaybackSnapshot? = null
    private val context = PlaybackContext()
    private val attempts = ArrayDeque<LogAttempt>()
    private var active: LogAttempt? = null
    private var waiting: Long? = null
    private var closed = false
    private var sequence = 0L
    private var lastSample = -1000L
    private var pending: ScheduledFuture<*>? = null
    private var urgent = false

    private fun endWait(at: Long) {
        waiting?.let { totals.waited += at - it }
        waiting = null
    }

    private fun finishAttempt(at: Long) {
        active?.let { it.elapsed = at - it.start }
        active = null
        endWait(at)
    }

    @Synchronized
    fun begin(engine: String, url: String, source: String): Attempt? {
        if (closed || !valid()) return null
        val at = now()
        finishAttempt(at)
        val protocol = when {
            source == "loopback" -> "LOCAL"
            source == "arquivo" || url.startsWith("content:") -> "FILE"
            url.substringBefore('?').endsWith(".m3u8", true) -> "HLS"
            url.substringBefore('?').endsWith(".mpd", true) -> "DASH"
            source == "HTTP" || source == "HTTPS" -> source
            else -> "—"
        }
        val row = LogAttempt(++totals.preparations, when (engine) {
            "Media3" -> "Media3"
            "libmpv" -> "MPV"
            else -> "—"
        }, protocol, at, AppDns.activeCloudflare, MobileUsage.currentTransport())
        if (attempts.size == 12) attempts.removeFirst()
        attempts.addLast(row)
        progress = PlaybackClock()
        lastOutput = null
        active = row
        checkpoint(true)
        return Attempt(row)
    }

    inner class Attempt(private val row: LogAttempt) {
        private val first = mutableSetOf<PlaybackTraceEvent>()

        fun finish() = synchronized(this@PlaybackLogRecorder) {
            if (active === row) finishAttempt(now())
        }

        fun hevc(report: HevcReport) = synchronized(this@PlaybackLogRecorder) {
            if (active !== row || !valid() || row.hevc?.error != null || row.hevc == report) return@synchronized
            row.hevc = report
            checkpoint(report.error != null)
        }

        fun failed(cancelled: Boolean) = synchronized(this@PlaybackLogRecorder) {
            if (active !== row || !valid()) return@synchronized
            if (cancelled) {
                row.cancelled++
                totals.cancelled++
            } else {
                row.failures++
                totals.failures++
                context.event(LogFact(now(), row.id, failed = true), incident = true)
                checkpoint(true)
            }
        }

        fun record(event: PlaybackTraceEvent, detail: String?, elapsedMs: Long?) = synchronized(this@PlaybackLogRecorder) {
            if (active !== row || !valid()) return@synchronized
            val at = now()
            var status: Int? = null
            var resource: String? = null
            if (event == PlaybackTraceEvent.RESPONSE) {
                val code = detail?.removePrefix("HTTP ")?.substringBefore(' ')?.toIntOrNull()
                    ?.takeIf { it in 100..599 } ?: return@synchronized
                row.responses++
                totals.responses++
                if (code == 404) {
                    row.misses++
                    totals.misses++
                }
                if (code in 300..399) {
                    row.redirects++
                    totals.redirects++
                }
                if (row.responses > 1 && code in 200..299) return@synchronized
                status = code
                resource = when (detail.substringAfter(" • ")) {
                    "manifesto" -> "MANIFEST"
                    "segmento" -> "SEGMENT"
                    "legenda" -> "SUB"
                    "áudio" -> "AUDIO"
                    else -> "MEDIA"
                }
            } else if (event.firstOnly && !first.add(event)) return@synchronized

            when (event) {
                PlaybackTraceEvent.DNS_END -> {
                    row.observed = detail?.substringBefore(" • ")?.takeIf { it in DNS }
                    row.lookupMs = elapsedMs?.takeIf { it >= 0 }
                }
                PlaybackTraceEvent.DECODER -> {
                    // Keep only known codec families. No free-form device or decoder strings.
                    row.mime = detail?.split(" • ")?.getOrNull(1)?.takeIf { it in FORMATS }
                    row.decoder = when {
                        detail == "MPV • hwdec=no" -> "MPV SW"
                        detail?.startsWith("OMX.") == true -> "OMX"
                        detail?.startsWith("c2.") == true -> "Codec2"
                        else -> null
                    }
                }
                PlaybackTraceEvent.FIRST_FRAME -> row.firstFrame = at - row.start
                PlaybackTraceEvent.BUFFERING -> if (waiting == null) {
                    waiting = at
                    row.waits++
                    totals.buffers++
                }
                PlaybackTraceEvent.RESUME, PlaybackTraceEvent.READY, PlaybackTraceEvent.PAUSE,
                PlaybackTraceEvent.ENDED -> endWait(at)
                PlaybackTraceEvent.ERROR -> {
                    endWait(at)
                    row.errors++
                    totals.errors++
                }
                PlaybackTraceEvent.SEEK -> row.seeks++
                PlaybackTraceEvent.RECOVERY -> totals.recoveries++
                PlaybackTraceEvent.SOURCE_CONFIRMED -> totals.changes++
                else -> Unit
            }
            val fact = LogFact(at, row.id, event, status, resource)
            context.event(fact, fact.critical || event == PlaybackTraceEvent.BUFFERING)
            checkpoint(fact.critical)
        }
    }

    @Synchronized
    fun live(kind: LiveTraceEvent, detail: Int?, code: Int?, aheadMs: Long?) {
        val row = active ?: return
        if (!valid() || kind !in LIVE_EVENTS) return
        val incident = kind == LiveTraceEvent.SegmentWait || kind == LiveTraceEvent.AudioUnderrun ||
            kind == LiveTraceEvent.ManifestTimeout || kind == LiveTraceEvent.Handoff
        context.event(LogFact(now(), row.id, status = code?.takeIf { it in 100..599 },
            live = kind, detail = detail, ahead = aheadMs), incident)
        checkpoint(incident)
    }

    @Synchronized
    fun switched(handoff: LiveHandoff, basis: SceneBasis, target: Long?, duration: Long?) {
        val row = active ?: return
        if (!valid() || row.transfer != null) return
        val offset = (handoff.capturedAt - origin).coerceAtLeast(0)
        row.transfer = LogSwitch(basis, offset, (now() - offset).coerceAtLeast(0), handoff.requestedMs,
            target, if (duration != null && target != null) duration - target else null)
        checkpoint(true)
    }

    @Synchronized
    override fun observe(snapshot: PlayerPlaybackSnapshot, generation: Any) {
        if (closed || !valid()) return
        val row = active ?: return
        val at = now()
        val advanced = progress.advance(snapshot, generation, at)
        totals.played += advanced
        val transfer = row.transfer
        val last = lastOutput
        if (transfer != null && transfer.jointMs == null && last != null && advanced > 0) {
            val audio = (last.renderedAudio >= 0 && snapshot.renderedAudio > last.renderedAudio) ||
                (last.audioPtsMs != null && (snapshot.audioPtsMs ?: -1) > last.audioPtsMs)
            if (audio) row.transfer = transfer.copy(jointMs = at - transfer.offset)
        }
        lastOutput = snapshot
        if (snapshot.isLive) kind = "LIVE"
        if (snapshot.isPlaying && !snapshot.isLoading) endWait(at)
        if (snapshot.videoWidth > 0 && snapshot.videoHeight > 0) {
            row.width = snapshot.videoWidth
            row.height = snapshot.videoHeight
        }
        snapshot.softwareVideo?.let { row.software = it }
        if (snapshot.droppedFrames >= 0) row.dropped = snapshot.droppedFrames
        if (at - lastSample < 1000) return
        lastSample = at
        context.sample(LogSample(
            at, row.id, when {
                snapshot.sourceInterrupted -> "!"
                snapshot.isEnded -> "END"
                snapshot.isLoading -> "WAIT"
                snapshot.isPlaying -> "PLAY"
                else -> "PAUSE"
            }, snapshot.positionMs, (snapshot.bufferedPositionMs - snapshot.positionMs).takeIf { it >= 0 },
            snapshot.renderedFrames.takeIf { it >= 0 }, snapshot.renderedAudio.takeIf { it >= 0 },
            bytes(), snapshot.audioPtsMs, snapshot.estimatedFrame,
        ), snapshot.isLoading)
        checkpoint(false)
    }

    @Synchronized
    override fun tracks(audio: Int, selectedAudio: Int, subtitles: Int, selectedSubtitles: Int) {
        val row = active ?: return
        if (!valid()) return
        row.audio = audio
        row.selectedAudio = selectedAudio
        row.subtitles = subtitles
        row.selectedSubtitles = selectedSubtitles
    }

    private fun snapshot(): PlaybackLog {
        val at = now()
        active?.let { it.elapsed = at - it.start }
        val counts = totals.copy(waited = totals.waited + (waiting?.let { at - it } ?: 0))
        return PlaybackLog(id, visit, AppVersionConfig.VERSION_NAME, started, kind, at, bytes(), closed,
            context.until > at, counts, attempts.map { it.copy() }, context.events(), context.samples(),
            context.omitted + totals.preparations - attempts.size, ++sequence)
    }

    // At most one pending checkpoint. A burst of callbacks never creates a queue of disk writes.
    private fun checkpoint(fast: Boolean) {
        if (pending != null && (!fast || urgent)) return
        if (pending?.cancel(false) == false) return
        urgent = fast
        pending = worker.schedule({
            val item = synchronized(this) {
                pending = null
                if (closed || !valid()) null else snapshot()
            }
            if (item != null) write(item)
        }, if (fast) 1L else 15L, TimeUnit.SECONDS)
    }

    override suspend fun mark(): Boolean {
        val saved = CompletableDeferred<Boolean>()
        synchronized(this) {
            if (closed || !valid()) return false
            context.event(LogFact(now(), totals.preparations, mark = true), incident = true)
            totals.marks++
            val record = snapshot()
            worker.execute { saved.complete(valid() && write(record)) }
        }
        return saved.await()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        pending?.cancel(false)
        finishAttempt(now())
        if (!valid() || totals.preparations == 0 && totals.marks == 0) return
        val record = snapshot()
        worker.execute { if (valid()) write(record) }
    }

    private companion object {
        val LIVE_EVENTS = setOf(
            LiveTraceEvent.AudioUnderrun, LiveTraceEvent.LookupScheduled, LiveTraceEvent.LookupStarted,
            LiveTraceEvent.LookupReady, LiveTraceEvent.LookupDiscarded, LiveTraceEvent.LookupUsed,
            LiveTraceEvent.LookupDeferred, LiveTraceEvent.LiveFallback, LiveTraceEvent.SegmentWait,
            LiveTraceEvent.Handoff, LiveTraceEvent.ManifestReload, LiveTraceEvent.ManifestRenew,
            LiveTraceEvent.ManifestLimit, LiveTraceEvent.ManifestTimeout, LiveTraceEvent.ManifestReady,
            LiveTraceEvent.ManifestUnavailable, LiveTraceEvent.StableProgress,
        )
        val DNS = setOf("sistema", "DoH", "cache", "loopback")
        val FORMATS = setOf("video/avc", "video/hevc", "video/av01", "video/dolby-vision",
            "video/x-vnd.on2.vp9", "video/x-vnd.on2.vp8", "video/mp4v-es", "video/mpeg2")
    }
}
