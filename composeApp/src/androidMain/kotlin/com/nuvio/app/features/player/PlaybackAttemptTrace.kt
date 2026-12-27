package com.nuvio.app.features.player

import android.os.SystemClock
import android.content.Context
import com.nuvio.app.core.network.LookupEvidence
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import com.nuvio.app.core.network.AppDns
import com.nuvio.app.features.profiles.ProfileRepository
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Response
import java.net.InetSocketAddress
import java.net.Proxy

@Serializable
internal enum class PlaybackTraceEvent(val firstOnly: Boolean = true) {
    DNS, DNS_END, DNS_FAILURE, CONNECTION, DECODER(false), P2P, CONNECT, TLS, TLS_END, RESPONSE, READY, FIRST_FRAME, AUDIO_ADVANCES,
    BUFFERING(false), RESUME(false), PAUSE(false), SEEK(false), NETWORK(false),
    RELOAD_SOURCES(false), SOURCE_CONFIRMED(false), POSITION_ADVANCES,
    MIME_RETRY(false), RECOVERY(false), ERROR(false), ENDED(false),
}

/** One local, bounded snapshot with structured fields only. No source or request identifiers. */
internal object PlaybackAttemptTrace {
    private const val RETENTION_MS = 15 * 60_000L
    private const val MAX_EVENTS = 40
    private const val MAX_ATTEMPTS = 3
    private val attempts = ArrayDeque<Attempt>()

    private val writer = Executors.newSingleThreadScheduledExecutor()
    private var storage: android.content.SharedPreferences? = null
    fun initialize(context: Context) {
        storage = context.getSharedPreferences("playback_attempts_v2", Context.MODE_PRIVATE)
        val prefs = storage ?: return
        writer.execute {
            prefs.all.keys.forEach { key -> persist(key, read(key)) }
        }
    }

    private fun read(key: String): List<Summary> = runCatching {
        Json.decodeFromString<List<Summary>>(storage?.getString(key, null) ?: "[]")
            .filter { System.currentTimeMillis() - it.saved in 0..RETENTION_MS }
    }.getOrDefault(emptyList())

    private fun persist(key: String, items: List<Summary>) {
        val editor = storage?.edit() ?: return
        if (items.isEmpty()) editor.remove(key) else editor.putString(key, Json.encodeToString(items))
        editor.commit()
    }

    fun clear() { queueClear(profileKey()) }

    // Serialize removal behind final snapshots of closed attempts. Do not wait under the lock.
    @Synchronized
    private fun queueClear(profile: String): java.util.concurrent.Future<Boolean>? {
        if (profileKey() != profile) return null
        attempts.filter { it.profile == profile }.forEach { it.finish() }
        attempts.removeAll { it.profile == profile }
        storage?.edit()?.remove(profile)?.apply()
        return writer.submit<Boolean> { storage?.edit()?.remove(profile)?.commit() == true }
    }

    fun clearFor(profile: String): Boolean = queueClear(profile)?.get() == true

    @Serializable
    data class Sample(
        val event: PlaybackTraceEvent,
        val ms: Long,
        val positionMs: Long? = null,
        val bufferedAheadMs: Long? = null,
        val detail: String? = null,
        val elapsedMs: Long? = null,
    )
    @Serializable
    data class Summary(
        val engine: String, val cloudflare: Boolean, val duration: Long, val samples: List<Sample>,
        val id: String, val session: String, val origin: String, val saved: Long,
        val hevc: HevcReport? = null,
    )

    internal class Attempt(
        val engine: String,
        val profile: String,
        val started: Long,
        val cloudflare: Boolean,
        private val id: String = UUID.randomUUID().toString(),
        private val session: String = id,
        val origin: String = "local",
        private val clock: () -> Long,
    ) {
        private val samples = mutableListOf<Sample>()
        private var finished: Long? = null
        @Volatile var log: PlaybackLogRecorder.Attempt? = null
        private var hevc: HevcReport? = null

        @Synchronized
        fun hevc(report: HevcReport) {
            if (finished != null || hevc?.error != null || hevc == report) return
            hevc = report
            log?.hevc(report)
            save()
        }

        @Synchronized
        fun record(event: PlaybackTraceEvent, positionMs: Long? = null, bufferedAheadMs: Long? = null,
                   detail: String? = null, elapsedMs: Long? = null) {
            if (finished != null) return
            // The short trace keeps only the first response. Count all responses in the session log.
            log?.record(event, detail, elapsedMs)
            if (event.firstOnly && samples.any { it.event == event }) return
            if (samples.size >= MAX_EVENTS) {
                val priority = setOf(PlaybackTraceEvent.ERROR, PlaybackTraceEvent.RECOVERY, PlaybackTraceEvent.DNS_FAILURE, PlaybackTraceEvent.ENDED)
                if (event !in priority) return
                val replace = samples.indexOfFirst { !it.event.firstOnly && it.event !in priority }
                // Keep the first error even when every stored event is high priority.
                val firstError = samples.indexOfFirst { it.event == PlaybackTraceEvent.ERROR }
                val fallback = samples.indices.firstOrNull { it != firstError && !samples[it].event.firstOnly }
                samples.removeAt(if (replace >= 0) replace else fallback ?: return)
            }
            samples += Sample(
                event,
                (clock() - started).coerceAtLeast(0L),
                positionMs?.coerceAtLeast(0L),
                bufferedAheadMs?.coerceAtLeast(0L), detail, elapsedMs,
            )
            save()
        }

        // Coalesce bursts of decoder/network callbacks. A closed or cleared attempt
        // cannot enqueue a delayed write after the final flush.
        private var pending: java.util.concurrent.ScheduledFuture<*>? = null
        private fun save() {
            if (storage == null) return
            if (finished == null) {
                if (pending == null) {
                    pending = writer.schedule({
                        synchronized(this) {
                            if (finished == null) {
                                pending = null
                                enqueue(summary())
                            }
                        }
                    }, 250, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            } else {
                pending?.cancel(false)
                pending = null
                enqueue(summary())
            }
        }

        private fun enqueue(item: Summary) {
            writer.execute {
                persist(profile, (listOf(item) + read(profile).filterNot { it.id == id }).take(MAX_ATTEMPTS))
            }
        }

        @Synchronized
        fun finish() {
            if (finished == null) {
                finished = clock()
                log?.finish()
                log = null
                save()
            }
        }

        @Synchronized
        fun expired(now: Long): Boolean = finished?.let { now - it > RETENTION_MS } ?: false

        @Synchronized
        fun summary(): Summary = Summary(engine, cloudflare, (finished ?: clock()) - started, samples.toList(), id, session, origin, System.currentTimeMillis(), hevc)

        fun listener() = object : EventListener() {
            private var began: Long? = null
            private var kind = "indeterminado"
            private var connecting = false
            private fun resource(call: Call) = when (call.request().url.pathSegments.last().substringAfterLast('.').lowercase()) {
                "mpd", "m3u8" -> "manifesto"
                "ts", "m4s" -> "segmento"
                "vtt", "srt", "ass" -> "legenda"
                "aac", "m4a" -> "áudio"
                else -> "mídia"
            }
            override fun dnsStart(call: Call, domainName: String) {
                began = clock()
                kind = if (domainName == "localhost") "loopback" else if (cloudflare) "indeterminado" else "sistema"
                LookupEvidence.begin { observed -> if (kind != "cache") kind = observed }
                record(PlaybackTraceEvent.DNS)
            }
            override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<java.net.InetAddress>) {
                LookupEvidence.end()
                val start = began ?: return
                began = null
                record(PlaybackTraceEvent.DNS_END, detail = "$kind • ${resource(call)}", elapsedMs = clock() - start)
                if (summary().samples.any { it.event == PlaybackTraceEvent.DNS_FAILURE } &&
                    summary().samples.none { it.detail == "DNS recuperado" }
                ) record(PlaybackTraceEvent.RECOVERY, detail = "DNS recuperado")
            }
            override fun callFailed(call: Call, ioe: java.io.IOException) {
                log?.failed(call.isCanceled())
                val start = began ?: return
                LookupEvidence.end()
                began = null
                record(PlaybackTraceEvent.DNS_FAILURE, detail = "lookup • ${resource(call)}", elapsedMs = clock() - start)
            }
            override fun connectionAcquired(call: Call, connection: okhttp3.Connection) {
                val host = call.request().url.host
                val via = when {
                    !connecting -> "reutilizada"
                    host in setOf("localhost", "127.0.0.1", "::1") -> "loopback"
                    ':' in host || host.all { it.isDigit() || it == '.' } -> "IP literal"
                    else -> "nova"
                }
                record(PlaybackTraceEvent.CONNECTION, detail = via)
            }
            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                connecting = true
                record(PlaybackTraceEvent.CONNECT)
            }
            override fun secureConnectStart(call: Call) = record(PlaybackTraceEvent.TLS)
            override fun secureConnectEnd(call: Call, handshake: okhttp3.Handshake?) = record(PlaybackTraceEvent.TLS_END)
            override fun responseHeadersEnd(call: Call, response: Response) = record(PlaybackTraceEvent.RESPONSE, detail = "HTTP ${response.code} • ${resource(call)}")
        }
    }

    @Synchronized
    fun start(engine: String, session: String, origin: String, log: PlaybackLogRecorder.Attempt? = null): Attempt {
        val profile = profileKey()
        attempts.removeAll { it.profile != profile || it.expired(SystemClock.elapsedRealtime()) }
        attempts.lastOrNull()?.finish()
        if (attempts.size == MAX_ATTEMPTS) attempts.removeFirst()
        return Attempt(
            engine, profile, SystemClock.elapsedRealtime(),
            AppDns.activeCloudflare, session = session, origin = origin, clock = SystemClock::elapsedRealtime,
        ).also {
            it.log = log
            attempts.addLast(it)
        }
    }

    @Synchronized
    fun recent(): List<Summary> {
        val profile = profileKey()
        attempts.removeAll { it.profile != profile || it.expired(SystemClock.elapsedRealtime()) }
        return (attempts.asReversed().map(Attempt::summary) + read(profile)).distinctBy { it.id }.take(MAX_ATTEMPTS)
    }

    @Synchronized
    fun torrent(delivered: Long, rate: Long, waiting: Int, connects: Long, disconnects: Long) {
        val profile = profileKey()
        attempts.lastOrNull()?.takeIf { it.profile == profile && it.origin == "loopback" }?.record(
            PlaybackTraceEvent.P2P,
            detail = "P2P • entregues $delivered B • $rate B/s • leituras pendentes $waiting • conexões $connects • quedas $disconnects",
        )
    }

    @Synchronized
    fun torrentFailed() {
        val profile = profileKey()
        attempts.lastOrNull()?.takeIf { it.profile == profile && it.engine == "Nuvio Engine" }?.apply {
            record(PlaybackTraceEvent.ERROR, detail = "P2P • falha antes da abertura do arquivo")
            finish()
        }
    }

    @Synchronized
    fun userAction(event: PlaybackTraceEvent) {
        val profile = profileKey()
        attempts.lastOrNull()?.takeIf { it.profile == profile }?.record(event)
    }

    private fun profileKey(): String {
        val profile = ProfileRepository.state.value.activeProfile
        val key = "${profile?.userId.orEmpty()}:${ProfileRepository.activeProfileId}"
        return MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

internal class PlaybackTraceHandle {
    @Volatile private var active: PlaybackAttemptTrace.Attempt? = null

    fun start(engine: String, channel: LivePlaybackChannel?, url: String) {
        val origin = when {
            isEngineLoopback(url) -> "loopback"
            url.startsWith("file:") || url.startsWith("/") -> "arquivo"
            url.startsWith("https:", true) -> "HTTPS"
            url.startsWith("http:", true) -> "HTTP"
            else -> "outro"
        }
        val log = (channel?.journal as? PlaybackLogRecorder)?.begin(engine, url, origin)
        active = PlaybackAttemptTrace.start(engine, channel?.traceId ?: UUID.randomUUID().toString(), origin, log)
    }

    fun record(event: PlaybackTraceEvent, positionMs: Long? = null, bufferedAheadMs: Long? = null, detail: String? = null) =
        active?.record(event, positionMs, bufferedAheadMs, detail) ?: Unit
    fun hevc(report: HevcReport) = active?.hevc(report) ?: Unit
    fun detail(event: PlaybackTraceEvent, detail: String) = active?.record(event, detail = detail) ?: Unit
    fun finish() = active?.finish() ?: Unit
    fun listener() = active?.listener() ?: EventListener.NONE
}


internal actual fun recordPlaybackSourceAction(action: PlaybackSourceAction) {
    val event = when (action) {
        PlaybackSourceAction.StartTorrent -> {
            PlaybackAttemptTrace.start("Nuvio Engine", UUID.randomUUID().toString(), "P2P")
                .record(PlaybackTraceEvent.P2P, detail = "Aguardando arquivo")
            return
        }
        PlaybackSourceAction.TorrentFailed -> return PlaybackAttemptTrace.torrentFailed()
        PlaybackSourceAction.ReloadList -> PlaybackTraceEvent.RELOAD_SOURCES
        PlaybackSourceAction.ConfirmSource -> PlaybackTraceEvent.SOURCE_CONFIRMED
        PlaybackSourceAction.ManifestUnavailable -> PlaybackTraceEvent.ERROR
        PlaybackSourceAction.RecoverSource -> PlaybackTraceEvent.RECOVERY
    }
    PlaybackAttemptTrace.userAction(event)
    LivePlaybackTrace.userAction(when (action) {
        PlaybackSourceAction.StartTorrent, PlaybackSourceAction.TorrentFailed -> return
        PlaybackSourceAction.ReloadList -> LiveTraceEvent.ReloadSources
        PlaybackSourceAction.ConfirmSource -> LiveTraceEvent.ConfirmSource
        PlaybackSourceAction.ManifestUnavailable -> LiveTraceEvent.ManifestUnavailable
        PlaybackSourceAction.RecoverSource -> LiveTraceEvent.Recovery
    })
}
