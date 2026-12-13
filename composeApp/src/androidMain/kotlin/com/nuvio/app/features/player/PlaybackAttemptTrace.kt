package com.nuvio.app.features.player

import android.os.SystemClock
import com.nuvio.app.core.network.AppDns
import com.nuvio.app.features.profiles.ProfileRepository
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Response
import java.net.InetSocketAddress
import java.net.Proxy

internal enum class PlaybackTraceEvent(val firstOnly: Boolean = true) {
    DNS, DNS_END, CONNECT, TLS, TLS_END, RESPONSE, READY, FIRST_FRAME, AUDIO_ADVANCES,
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

    data class Sample(
        val event: PlaybackTraceEvent,
        val ms: Long,
        val positionMs: Long? = null,
        val bufferedAheadMs: Long? = null,
    )
    data class Summary(val engine: String, val cloudflare: Boolean, val duration: Long, val samples: List<Sample>)

    internal class Attempt(
        val engine: String,
        val profile: String,
        val started: Long,
        val cloudflare: Boolean,
        private val clock: () -> Long,
    ) {
        private val samples = mutableListOf<Sample>()
        private var finished: Long? = null

        @Synchronized
        fun record(event: PlaybackTraceEvent, positionMs: Long? = null, bufferedAheadMs: Long? = null) {
            if (finished != null || samples.size >= MAX_EVENTS || (event.firstOnly && samples.any { it.event == event })) {
                return
            }
            samples += Sample(
                event,
                (clock() - started).coerceAtLeast(0L),
                positionMs?.coerceAtLeast(0L),
                bufferedAheadMs?.coerceAtLeast(0L),
            )
        }

        @Synchronized
        fun finish() {
            if (finished == null) finished = clock()
        }

        @Synchronized
        fun expired(now: Long): Boolean = finished?.let { now - it > RETENTION_MS } ?: false

        @Synchronized
        fun summary(): Summary = Summary(engine, cloudflare, (finished ?: clock()) - started, samples.toList())

        fun listener() = object : EventListener() {
            override fun dnsStart(call: Call, domainName: String) = record(PlaybackTraceEvent.DNS)
            override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<java.net.InetAddress>) =
                record(PlaybackTraceEvent.DNS_END)
            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) =
                record(PlaybackTraceEvent.CONNECT)
            override fun secureConnectStart(call: Call) = record(PlaybackTraceEvent.TLS)
            override fun secureConnectEnd(call: Call, handshake: okhttp3.Handshake?) = record(PlaybackTraceEvent.TLS_END)
            override fun responseHeadersEnd(call: Call, response: Response) = record(PlaybackTraceEvent.RESPONSE)
        }
    }

    @Synchronized
    fun start(engine: String): Attempt {
        val profile = profileKey()
        attempts.removeAll { it.profile != profile || it.expired(SystemClock.elapsedRealtime()) }
        attempts.lastOrNull()?.finish()
        if (attempts.size == MAX_ATTEMPTS) attempts.removeFirst()
        return Attempt(
            engine, profile, SystemClock.elapsedRealtime(),
            AppDns.activeCloudflare, SystemClock::elapsedRealtime,
        ).also(attempts::addLast)
    }

    @Synchronized
    fun recent(): List<Summary> {
        val profile = profileKey()
        attempts.removeAll { it.profile != profile || it.expired(SystemClock.elapsedRealtime()) }
        return attempts.asReversed().map(Attempt::summary)
    }

    @Synchronized
    fun userAction(event: PlaybackTraceEvent) {
        val profile = profileKey()
        attempts.lastOrNull()?.takeIf { it.profile == profile }?.record(event)
    }

    private fun profileKey(): String {
        val profile = ProfileRepository.state.value.activeProfile
        return "${profile?.userId.orEmpty()}:${ProfileRepository.activeProfileId}"
    }
}

internal class PlaybackTraceHandle {
    @Volatile private var active: PlaybackAttemptTrace.Attempt? = null

    fun start(engine: String) {
        active = PlaybackAttemptTrace.start(engine)
    }

    fun record(event: PlaybackTraceEvent, positionMs: Long? = null, bufferedAheadMs: Long? = null) =
        active?.record(event, positionMs, bufferedAheadMs) ?: Unit
    fun finish() = active?.finish() ?: Unit
    fun listener() = active?.listener() ?: EventListener.NONE
}


internal actual fun recordPlaybackSourceAction(action: PlaybackSourceAction) {
    val event = when (action) {
        PlaybackSourceAction.ReloadList -> PlaybackTraceEvent.RELOAD_SOURCES
        PlaybackSourceAction.ConfirmSource -> PlaybackTraceEvent.SOURCE_CONFIRMED
        PlaybackSourceAction.ManifestUnavailable -> PlaybackTraceEvent.ERROR
        PlaybackSourceAction.RecoverSource -> PlaybackTraceEvent.RECOVERY
    }
    PlaybackAttemptTrace.userAction(event)
    LivePlaybackTrace.userAction(when (action) {
        PlaybackSourceAction.ReloadList -> LiveTraceEvent.ReloadSources
        PlaybackSourceAction.ConfirmSource -> LiveTraceEvent.ConfirmSource
        PlaybackSourceAction.ManifestUnavailable -> LiveTraceEvent.ManifestUnavailable
        PlaybackSourceAction.RecoverSource -> LiveTraceEvent.Recovery
    })
}
