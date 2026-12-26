package com.nuvio.app.features.player

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import com.nuvio.app.features.profiles.ProfileRepository
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal enum class LiveTraceEvent {
    Attempt, Startup, Playing, Pause, Rebuffer, Idle, Ended, FirstFrame, LoadError, LoadCanceled, Error, Tracks,
    AudioAdvance, AudioUnderrun, ReloadSources, ConfirmSource, Recovery, Closed,
    LookupScheduled, LookupStarted, LookupReady, LookupDiscarded, LookupUsed, LookupDeferred, LiveFallback, SegmentWait, Handoff,
    ManifestReload, ManifestRenew, ManifestLimit, ManifestTimeout, ManifestReady, ManifestUnavailable, StableProgress,
}

@Serializable
internal data class LiveTraceIncident(
    val attempt: Int,
    val kind: LiveTraceEvent,
    val offsetMs: Long,
    val durationMs: Long? = null,
    val detail: Int? = null,
    val code: Int? = null,
    val closedBy: LiveTraceEvent? = null,
    val resource: LiveResource? = null,
    val beforeFrame: Boolean? = null,
    val aheadMs: Long? = null,
)

@Serializable
internal data class LiveTraceSample(
    val attempt: Int,
    val offsetMs: Long,
    val positionMs: Long,
    val bufferedAheadMs: Long,
    val playing: Boolean,
    val videoFrames: Int?,
    val videoFramesDelta: Int?,
    val sinceAudioAdvanceMs: Long?,
    val audioBuffers: Int? = null,
)

@Serializable
internal data class LiveTraceReport(
    val session: String,
    val attempts: Int,
    val incidents: List<LiveTraceIncident>,
    val samples: List<LiveTraceSample>,
)

internal object LivePlaybackTrace {
    private const val MAX_INCIDENTS = 128
    private const val MAX_SAMPLES = 96
    private const val SAMPLE_INTERVAL_MS = 30_000L
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private data class Write(val key: String, val generation: Long, val report: LiveTraceReport)
    private val generations = mutableMapOf<String, Long>()
    private val pending = Channel<Write>(capacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    @Volatile private var preferences: SharedPreferences? = null
    private var current: Session? = null
    private val latestInMemory = LinkedHashMap<String, LiveTraceReport>()

    init {
        writer.launch {
            for ((key, generation, report) in pending) {
                val encoded = Json.encodeToString(LiveTraceReport.serializer(), report)
                synchronized(this@LivePlaybackTrace) {
                    if (generation == (generations[key] ?: 0L)) preferences?.edit()?.putString(key, encoded)?.apply()
                }
            }
        }
    }

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences("live_playback_diagnostics", Context.MODE_PRIVATE)
    }

    private class Session(val channel: LivePlaybackChannel, val profile: String, val started: Long) {
        private val storedProfile = storageKey(profile)
        val id: String = UUID.randomUUID().toString().substringBefore('-')
        var ordinal = 0
        var owner: Handle? = null
        var phase = LiveTraceEvent.Startup
        var phaseSince = started
        var hasPlayed = false
        var firstFrame = false
        var lastAudioAdvance: Long? = null
        var lastSample = Long.MIN_VALUE
        var recoverySamplingUntil = 0L
        var previousFrames: Int? = null
        val incidents = ArrayDeque<LiveTraceIncident>()
        val samples = ArrayDeque<LiveTraceSample>()

        fun record(kind: LiveTraceEvent, now: Long, detail: Int? = null, code: Int? = null) {
            add(LiveTraceIncident(ordinal, kind, now - started, detail = detail, code = code))
        }

        fun add(incident: LiveTraceIncident) {
            if (incidents.size == MAX_INCIDENTS) incidents.removeFirst()
            incidents.addLast(incident)
        }

        fun transition(next: LiveTraceEvent, now: Long) {
            if (phase == next) return
            add(LiveTraceIncident(ordinal, phase, phaseSince - started, now - phaseSince, closedBy = next))
            phase = next
            phaseSince = now
        }

        fun persist() {
            val report = LiveTraceReport(id, ordinal, incidents.toList(), samples.toList())
            latestInMemory[profile] = report
            if (latestInMemory.size > 8) latestInMemory.remove(latestInMemory.keys.first())
            pending.trySend(Write(storedProfile, generations[storedProfile] ?: 0L, report))
        }
    }

    class Handle(private val channel: LivePlaybackChannel?) {
        private val profile = profileKey()
        private val key = storageKey(profile)
        private val created = synchronized(LivePlaybackTrace) { generations[key] ?: 0L }
        private var disposed = false

        internal fun retire() {
            disposed = true
        }

        fun prepare() = synchronized(LivePlaybackTrace) {
            val session = current
            if (created != (generations[key] ?: 0L)) return@synchronized
            if (!disposed && session != null && session.channel === channel && session.profile == profile) {
                attach(session, SystemClock.elapsedRealtime())
            }
        }

        private fun attach(session: Session, now: Long) {
            if (session.ordinal > 0) session.transition(LiveTraceEvent.Closed, now)
            if (session.owner !== this) session.owner?.retire()
            session.owner = this
            session.ordinal++
            session.phase = LiveTraceEvent.Startup
            session.phaseSince = now
            session.hasPlayed = false
            session.firstFrame = false
            session.lastAudioAdvance = null
            session.lastSample = Long.MIN_VALUE
            session.previousFrames = null
            session.record(LiveTraceEvent.Attempt, now)
            session.persist()
        }

        fun snapshot(
            live: Boolean,
            position: Long,
            ahead: Long,
            playing: Boolean,
            playWhenReady: Boolean,
            buffering: Boolean,
            ended: Boolean,
            videoFrames: Int?,
            audioBuffers: Int? = null,
        ) = synchronized(LivePlaybackTrace) {
            val channel = channel ?: return@synchronized
            // A stale callback may arrive after a profile change or disposal.
            if (disposed || channel.profileId != ProfileRepository.activeProfileId || profile != profileKey()) return@synchronized
            if (created != (generations[key] ?: 0L)) return@synchronized
            val now = SystemClock.elapsedRealtime()
            val existing = current
            val session = if (existing?.channel !== channel || existing.profile != profile) {
                if (!live) return@synchronized
                existing?.let { finish(it.channel) }
                Session(channel, profile, now).also { current = it; attach(it, now) }
            } else existing
            if (session.owner !== this) return@synchronized
            if (playing) session.hasPlayed = true
            val phase = when {
                ended -> LiveTraceEvent.Ended
                !playWhenReady -> LiveTraceEvent.Pause
                buffering && session.hasPlayed -> LiveTraceEvent.Rebuffer
                buffering -> LiveTraceEvent.Startup
                playing -> LiveTraceEvent.Playing
                else -> LiveTraceEvent.Idle
            }
            var changed = phase != session.phase
            session.transition(phase, now)
            val interval = if (now < session.recoverySamplingUntil) 5_000L else SAMPLE_INTERVAL_MS
            if (session.lastSample == Long.MIN_VALUE || now - session.lastSample >= interval) {
                if (session.samples.size == MAX_SAMPLES) session.samples.removeFirst()
                val previous = session.previousFrames
                val delta = if (videoFrames != null && previous != null) (videoFrames - previous).coerceAtLeast(0) else null
                session.samples.addLast(LiveTraceSample(
                    session.ordinal, now - session.started, position, ahead, playing, videoFrames,
                    delta, session.lastAudioAdvance?.let { now - it }, audioBuffers,
                ))
                session.previousFrames = videoFrames
                session.lastSample = now
                changed = true
            }
            if (changed) session.persist()
        }

        fun event(
            kind: LiveTraceEvent, detail: Int? = null, code: Int? = null, resource: LiveResource? = null,
            beforeFrame: Boolean? = null, aheadMs: Long? = null,
        ) = synchronized(LivePlaybackTrace) {
            val session = current ?: return@synchronized
            if (disposed || session.owner !== this || profile != profileKey()) return@synchronized
            val now = SystemClock.elapsedRealtime()
            if (kind == LiveTraceEvent.FirstFrame) {
                if (session.firstFrame) return@synchronized
                session.firstFrame = true
            }
            if (kind == LiveTraceEvent.ManifestReady) {
                session.lastSample = Long.MIN_VALUE
                session.recoverySamplingUntil = now + 80_000L
            }
            if (kind == LiveTraceEvent.AudioAdvance) session.lastAudioAdvance = now
            (channel?.journal as? PlaybackLogRecorder)?.live(kind, detail, code, aheadMs)
            session.add(LiveTraceIncident(session.ordinal, kind, now - session.started, detail = detail, code = code,
                resource = resource, beforeFrame = beforeFrame, aheadMs = aheadMs))
            session.persist()
        }

        fun detach() = synchronized(LivePlaybackTrace) {
            disposed = true
            current?.takeIf { it.owner === this }?.let {
                it.transition(LiveTraceEvent.Closed, SystemClock.elapsedRealtime())
                it.owner = null
                it.persist()
            }
        }
    }

    @Synchronized
    fun userAction(event: LiveTraceEvent) {
        val session = current?.takeIf { it.profile == profileKey() } ?: return
        session.record(event, SystemClock.elapsedRealtime())
        session.persist()
    }

    @Synchronized
    fun finish(channel: LivePlaybackChannel) {
        val session = current?.takeIf { it.channel === channel } ?: return
        session.transition(LiveTraceEvent.Closed, SystemClock.elapsedRealtime())
        session.owner?.retire()
        session.record(LiveTraceEvent.Closed, SystemClock.elapsedRealtime())
        session.persist()
        current = null
    }

    fun profileToken(): String = storageKey(profileKey())

    /** Called off the UI thread after confirmation. Invalidate queued samples before removal. */
    @Synchronized
    fun clearFor(token: String): Boolean {
        val profile = profileKey()
        if (storageKey(profile) != token) return false
        generations[token] = (generations[token] ?: 0L) + 1
        if (current?.profile == profile) {
            current?.owner?.retire()
            current = null
        }
        latestInMemory.remove(profile)
        return preferences?.edit()?.remove(token)?.commit() == true
    }

    fun latest(): LiveTraceReport? {
        val profile = profileKey()
        synchronized(this) {
            current?.takeIf { it.profile == profile }?.let {
                return LiveTraceReport(it.id, it.ordinal, it.incidents.toList(), it.samples.toList())
            }
            latestInMemory[profile]?.let { return it }
        }
        return preferences?.getString(storageKey(profile), null)?.let { raw ->
            runCatching { Json.decodeFromString(LiveTraceReport.serializer(), raw) }.getOrNull()
        }
    }

    private fun profileKey(): String {
        val profile = ProfileRepository.state.value.activeProfile
        return "${profile?.userId.orEmpty()}:${ProfileRepository.activeProfileId}"
    }

    private fun storageKey(profile: String): String = MessageDigest.getInstance("SHA-256")
        .digest(profile.encodeToByteArray()).joinToString("") { "%02x".format(it) }
}

internal actual fun finishLivePlaybackChannel(channel: LivePlaybackChannel) = LivePlaybackTrace.finish(channel)
