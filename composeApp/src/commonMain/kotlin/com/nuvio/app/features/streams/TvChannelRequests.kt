package com.nuvio.app.features.streams

import io.ktor.http.Url
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.TimeSource

private val started = TimeSource.Monotonic.markNow()
internal val tvChannelRequests = TvChannelRequests { started.elapsedNow().inWholeMilliseconds }

/** Only new TV source searches pass here. A cache hit, segment or player repair never uses this budget. */
internal class TvChannelRequests(private val now: () -> Long) {
    private data class Scope(val profile: Int, val scheme: String, val host: String, val port: Int)
    private class Window {
        val channels = mutableMapOf<String, Long>()
        var last: String? = null
    }

    private val windows = mutableMapOf<Scope, Window>()
    private val lock = SynchronizedObject()

    /** Return the wait in milliseconds. Refusing a tap must not push its deadline forward. */
    fun reserve(profile: Int, manifest: String, channel: String): Long {
        val url = runCatching { Url(manifest) }.getOrNull() ?: return 0L
        val scope = Scope(profile, url.protocol.name, url.host.lowercase(), url.port)
        return synchronized(lock) {
            val time = now()
            windows.values.forEach { window ->
                window.channels.entries.removeAll { time - it.value >= 60_000L }
            }
            windows.keys.removeAll { windows[it]?.channels?.isEmpty() == true }
            val window = windows.getOrPut(scope) { Window() }
            val previous = window.last?.let(window.channels::get)
            val interval = if (previous != null && window.last != channel) 800L - (time - previous) else 0L
            val distinct = if (channel !in window.channels && window.channels.size >= 18) {
                60_000L - (time - window.channels.values.min())
            } else 0L
            val wait = maxOf(0L, interval, distinct)
            if (wait == 0L) {
                window.channels[channel] = time
                window.last = channel
            }
            wait
        }
    }
}
