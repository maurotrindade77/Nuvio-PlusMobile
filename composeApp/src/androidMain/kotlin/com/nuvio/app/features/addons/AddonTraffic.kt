package com.nuvio.app.features.addons

import com.nuvio.app.core.sync.ContentDiagnostics
import com.nuvio.app.features.home.CatalogWindow
import com.nuvio.app.features.player.retryAfterDelayMs
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import okio.ForwardingSource
import okio.buffer

/** Only thrown before sending a single byte of the initial HTTP request. */
internal class StreamNotSent : ProtocolException("Stream search paused")
internal class StreamExchange(val started: AtomicBoolean = AtomicBoolean(false))

internal class AddonDeferred(override val status: Int, override val waitMs: Long) :
    ProtocolException("Add-on HTTP $status. Retry later."), AddonPause

/** Shared by installed add-on API calls only. The player, DNS, scrapers and images use separate clients. */
internal val installedAddonTraffic = AddonTraffic()

internal class AddonTraffic(
    private val now: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val wall: () -> Long = System::currentTimeMillis,
) {
    private data class Origin(val scheme: String, val host: String, val port: Int)
    private fun HttpUrl.origin() = Origin(scheme, host, port)
    private class Ticket(val stream: Boolean, val since: Long)
    internal data class Counts(val sent: Long, val deferred: Long, val canceled: Long, val peak: Int)
    private class Window {
        val starts = ArrayDeque<Long>()
        val queue = mutableListOf<Ticket>()
        var active = 0
        var peak = 0
        var deadline = Long.MIN_VALUE
        var status = 429
        var sent = 0L
        var deferred = 0L
        var canceled = 0L
        fun checkPause(time: Long) {
            if (deadline > time) {
                deferred++
                ContentDiagnostics.deferred()
                throw AddonDeferred(status, deadline - time)
            }
        }
    }
    private val windows = linkedMapOf<Origin, Window>()

    private fun HttpUrl.serverKey() = "$scheme://$host:$port"

    // Do not consume a permit or delay an explicit HTTP error. Cache, redirect
    // and cooldown decisions remain in the existing HTTP client.
    fun catalogWindow(url: HttpUrl): CatalogWindow = synchronized(windows) {
        val w = windows[url.origin()]
        val time = now()
        val wait = if (w == null || w.deadline > time || w.starts.size < 4) 0L
            else (1_000L - (time - w.starts.first())).coerceIn(0L, 1_000L)
        CatalogWindow(url.serverKey(), wait)
    }

    // No request paths, tokens or response contents in diagnostics.
    fun counts(url: HttpUrl): Counts = synchronized(windows) {
        val w = windows[url.origin()] ?: return Counts(0, 0, 0, 0)
        Counts(w.sent, w.deferred, w.canceled, w.peak)
    }

    fun protect(
        client: OkHttpClient,
        stream: Boolean,
        access: AddonAccess? = null,
        demand: StreamDemand? = null,
    ) = client.newBuilder()
        .addInterceptor { chain ->
            if (access?.allowed() == false) {
                ContentDiagnostics.cancelled()
                throw ProtocolException("Add-on disabled")
            }
            synchronized(windows) { windows[chain.request().url.origin()]?.checkPause(now()) }
            try {
                chain.proceed(chain.request())
            } catch (failure: java.io.IOException) {
                if (chain.call().isCanceled()) ContentDiagnostics.cancelled()
                throw failure
            }
        }
        // Count real exchanges only, including cache revalidations and redirected requests.
        .addNetworkInterceptor { chain -> exchange(chain, stream, access, demand) }
        .build()

    private fun exchange(
        chain: Interceptor.Chain,
        stream: Boolean,
        access: AddonAccess?,
        demand: StreamDemand?,
    ): Response {
        val window = acquire(chain, stream, access, demand)
        val released = AtomicBoolean(false)
        fun release() {
            if (released.compareAndSet(false, true)) synchronized(windows) { window.active-- }
        }
        try {
            val response = chain.proceed(chain.request())
            val raw = response.header("Retry-After")
            // A valid server deadline always wins. Do not retry or replay an event here.
            val wait = retryAfterDelayMs(raw, wall()) ?: when (response.code) {
                429 -> 1_000L
                503 -> 5_000L
                else -> 0L
            }
            val delayedRedirect = response.isRedirect && wait > 0
            if (wait > 0 && (response.code == 429 || response.code == 503 || delayedRedirect)) {
                synchronized(windows) {
                    val start = now()
                    val end = if (start > Long.MAX_VALUE - wait) Long.MAX_VALUE else start + wait
                    if (end > window.deadline) {
                        window.deadline = end
                        window.status = if (delayedRedirect) 503 else response.code
                    }
                }
            }
            if (delayedRedirect) {
                response.close()
                throw AddonDeferred(503, wait)
            }
            // OkHttp parses a numeric 503 Retry-After as Int. Preserve the actual deadline above.
            val adjusted = if (response.code == 503 && !raw.isNullOrBlank() && raw.all { it.isDigit() } && raw.toIntOrNull() == null) {
                response.newBuilder().header("Retry-After", Int.MAX_VALUE.toString()).build()
            } else response
            val body = adjusted.body
            if (body.contentLength() == 0L) {
                release()
                return adjusted
            }
            // Network interceptors return as soon as headers arrive. Retain the slot while
            // OkHttp consumes the payload, including redirects, exceptions and early close.
            return adjusted.newBuilder().body(object : ResponseBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                private val bufferedBody = object : ForwardingSource(body.source()) {
                    override fun read(sink: Buffer, byteCount: Long): Long = try {
                        super.read(sink, byteCount).also { if (it == -1L) release() }
                    } catch (failure: Throwable) {
                        release()
                        throw failure
                    }
                    override fun close() = try { super.close() } finally { release() }
                }.buffer()
                override fun source() = bufferedBody
            }).build()
        } catch (failure: Throwable) {
            release()
            throw failure
        }
    }

    private fun acquire(
        chain: Interceptor.Chain,
        stream: Boolean,
        access: AddonAccess?,
        demand: StreamDemand?,
    ): Window {
        val streamKey = if (stream) {
            val digest = chain.request().url.toString().encodeUtf8().sha256()
            Buffer().write(digest).readLong()
        } else null
        val timer = ContentDiagnostics.start()
        val ticket = Ticket(stream, now())
        val window = synchronized(windows) {
            val time = now()
            if (windows.size >= 128) windows.values.removeAll {
                it.active == 0 && it.queue.isEmpty() && it.deadline <= time &&
                    (it.starts.isEmpty() || time - it.starts.first() >= 1000 && time - it.starts.last() >= 1000)
            }
            windows.getOrPut(chain.request().url.origin()) { Window() }.also { it.queue.add(ticket) }
        }
        try {
            while (true) {
                synchronized(windows) {
                    if (chain.call().isCanceled() || access?.allowed() == false) {
                        if (!chain.call().isCanceled()) ContentDiagnostics.cancelled()
                        window.canceled++
                        throw InterruptedIOException("Canceled")
                    }
                    // A queued call releases its OkHttp thread and place in line.
                    // Never replay a redirect or retry that already used a permit.
                    val lookup = chain.request().tag(StreamExchange::class.java)
                    if (demand?.paused?.value == true) {
                        if (lookup != null && !lookup.started.get()) throw StreamNotSent()
                        throw ProtocolException("Stream search is no longer visible")
                    }
                    val time = now()
                    window.checkPause(time)
                    while (window.starts.isNotEmpty() && time - window.starts.first() >= 1000) window.starts.removeFirst()
                    val first = window.queue.first()
                    val next = if (time - first.since >= 1000) first else window.queue.firstOrNull { it.stream } ?: first
                    if (ticket === next && window.active < 3 && window.starts.size < 4) {
                        window.queue.remove(ticket)
                        window.starts.addLast(time)
                        window.active++
                        window.sent++
                        lookup?.started?.set(true)
                        ContentDiagnostics.sent(streamKey)
                        window.peak = maxOf(window.peak, window.active)
                        return window
                    }
                }
                Thread.sleep(20)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted")
        } finally {
            synchronized(windows) { window.queue.remove(ticket) }
            ContentDiagnostics.queue(timer, chain.request().url.serverKey(), now() - ticket.since, transport = true)
        }
    }
}
