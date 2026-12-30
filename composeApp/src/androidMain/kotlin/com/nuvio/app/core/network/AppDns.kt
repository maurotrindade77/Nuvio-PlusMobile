package com.nuvio.app.core.network

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Looper
import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Dns
import okhttp3.OkHttpClient

/**
 * One choice and one DoH cache per process. The lifetime and preference model is
 * adapted from NvAndroidNetwork in Nuvio Native Legacy by Mauro Trindade, GPL-3.0.
 */
internal object AppDns {
    private const val KEY = "cloudflare_doh"
    private lateinit var preferences: SharedPreferences

    internal class Session(
        val cloudflareEnabled: Boolean,
        systemDns: Dns = Dns.SYSTEM,
        private val createResolver: () -> CloudflareDns = { CloudflareDns.create() },
        initialNetworkAvailable: Boolean = true,
        private val now: () -> Long = ::dnsMonotonicMillis,
        private val mayWaitForNetwork: () -> Boolean = { true },
    ) {
        private class Generation(val available: Boolean, val replacementDeadline: Long? = null) {
            var resolver: CloudflareDns? = null
        }

        private val lock = ReentrantLock()
        private val networkAvailable = lock.newCondition()
        private var generation = Generation(initialNetworkAvailable)
        private var closed = false

        val dns: Dns = IPv4FirstDns(
            if (cloudflareEnabled) {
                object : Dns {
                    override fun lookup(hostname: String) = lookupCloudflare(hostname)
                }
            } else {
                systemDns
            }
        )

        val diagnostic = DnsDiagnostic(now = now)
        val httpClient by lazy { configure(OkHttpClient.Builder(), preferIpv4 = false).build() }

        fun configure(builder: OkHttpClient.Builder, preferIpv4: Boolean): OkHttpClient.Builder =
            builder.apply {
                if (cloudflareEnabled) {
                    // An HTTP proxy could resolve origin names without OkHttp's DNS.
                    dns(this@Session.dns)
                    proxy(Proxy.NO_PROXY)
                } else if (preferIpv4) {
                    dns(IPv4FirstDns())
                }
            }

        private fun lookupCloudflare(hostname: String): List<InetAddress> {
            val deadline = now() + CloudflareDns.TOTAL_MS
            CloudflareDns.localAddresses(hostname)?.let { return it }
            val initial = lock.withLock { generation }
            try {
                return lookupIn(initial, hostname, deadline)
            } catch (error: CloudflareDns.LookupFailure) {
                if (error is CloudflareDns.InvalidHost || Thread.currentThread().isInterrupted) throw error
                // Only a replacement network can make a failed lookup eligible for recovery.
                val next = awaitReplacement(initial, deadline) ?: throw error
                return lookupIn(next, hostname, deadline)
            }
        }

        private fun resolverFor(expected: Generation, deadline: Long): CloudflareDns = lock.withLock {
            if (closed || generation !== expected) throw CloudflareDns.GenerationClosed()
            if (!expected.available || now() >= deadline || Thread.currentThread().isInterrupted) {
                throw CloudflareDns.Unavailable()
            }
            expected.resolver ?: createResolver().also { expected.resolver = it }
        }

        private fun lookupIn(expected: Generation, hostname: String, deadline: Long): List<InetAddress> {
            val addresses = resolverFor(expected, deadline).lookup(hostname, deadline)
            lock.withLock {
                if (closed || generation !== expected) throw CloudflareDns.GenerationClosed()
                if (now() >= deadline || Thread.currentThread().isInterrupted) throw CloudflareDns.Unavailable()
            }
            return addresses
        }

        private fun awaitReplacement(previous: Generation, deadline: Long): Generation? = lock.withLock {
            // A lookup can start between onLost and onAvailable. Share the handoff
            // window with those callers without adding a new wait on every offline request.
            if (closed || (generation === previous && previous.replacementDeadline == null) ||
                now() >= deadline || Thread.currentThread().isInterrupted
            ) return null
            val waitUntil = minOf(deadline, generation.replacementDeadline ?: (now() + REPLACEMENT_WAIT_MS))
            var waitNanos = TimeUnit.MILLISECONDS.toNanos(waitUntil - now())
            while (!closed && !generation.available) {
                if (waitNanos <= 0 || now() >= waitUntil || !mayWaitForNetwork()) return null
                try {
                    waitNanos = networkAvailable.awaitNanos(waitNanos)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
            generation.takeIf { !closed && now() < waitUntil && !Thread.currentThread().isInterrupted }
        }

        fun test() = lock.withLock {
            if (closed) return@withLock
            val expected = generation
            diagnostic.start { start -> resolverFor(expected, start + CloudflareDns.TOTAL_MS).probe(start) }
        }

        fun networkChanged(available: Boolean = true) = replaceNetwork(available, shutdown = false)

        fun internetRestored() {
            if (cloudflareEnabled) lock.withLock { generation.resolver }?.internetRestored()
        }

        fun close() = replaceNetwork(available = false, shutdown = true)

        private fun replaceNetwork(available: Boolean, shutdown: Boolean) {
            val obsolete = lock.withLock {
                if (closed) return
                val previous = generation.resolver
                diagnostic.networkChanged()
                closed = shutdown
                generation = Generation(available, if (available || shutdown) null else now() + REPLACEMENT_WAIT_MS)
                networkAvailable.signalAll()
                previous
            }
            obsolete?.close()
        }
    }

    private const val REPLACEMENT_WAIT_MS = 1000L

    // The application initializes this before constructing its HTTP clients.
    @Volatile private var session = Session(cloudflareEnabled = false)
    private var registration: Pair<ConnectivityManager, ConnectivityManager.NetworkCallback>? = null
    private val preference = MutableStateFlow(false)
    val requestedCloudflare = preference.asStateFlow()
    private val networkChangeCounter = MutableStateFlow(0L)
    val networkChanges = networkChangeCounter.asStateFlow()
    // A transport can regain Internet access without changing its network or DNS generation.
    private val validated = MutableStateFlow(true)
    val internetValidated = validated.asStateFlow()
    val activeCloudflare get() = session.cloudflareEnabled
    val diagnostic get() = session.diagnostic.snapshots

    fun openConnection(url: String, client: () -> OkHttpClient = { session.httpClient }): HttpURLConnection {
        val target = URL(url)
        return if (activeCloudflare) DnsHttpConnection(target, client())
        else target.openConnection() as HttpURLConnection
    }

    @Synchronized
    fun initialize(
        context: Context,
        now: () -> Long = SystemClock::elapsedRealtime,
        createResolver: () -> CloudflareDns = { CloudflareDns.create(now) },
    ) {
        registration?.let { (manager, callback) -> manager.unregisterNetworkCallback(callback) }
        registration = null
        session.close()
        preferences = context.getSharedPreferences("app_network", Context.MODE_PRIVATE)
        val enabled = preferences.getBoolean(KEY, false)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val initialNetwork = connectivity?.activeNetwork
        validated.value = connectivity == null || (initialNetwork != null &&
            connectivity.getNetworkCapabilities(initialNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
        val current = Session(
            enabled,
            createResolver = createResolver,
            initialNetworkAvailable = connectivity == null || initialNetwork != null,
            now = now,
            mayWaitForNetwork = { Looper.myLooper() != Looper.getMainLooper() },
        )
        session = current
        preference.value = enabled
        if (connectivity == null) return

        val callback = object : ConnectivityManager.NetworkCallback() {
            private var network = initialNetwork
            private var link = initialNetwork?.let(connectivity::getLinkProperties)

            private fun changed(available: Boolean = true) {
                current.networkChanged(available)
                networkChangeCounter.value += 1L
            }

            override fun onAvailable(network: Network) {
                if (current !== session || this.network == network) return
                this.network = network
                if (current === session) validated.value = false
                link = null
                changed()
            }

            override fun onLost(network: Network) {
                if (current !== session || this.network != network) return
                this.network = null
                if (current === session) validated.value = false
                link = null
                changed(available = false)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (current !== session || network != this.network) return
                val online = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                // Clear stale failures before a suspended player wakes and retries.
                if (online && !validated.value) current.internetRestored()
                validated.value = online
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (current !== session || this.network != network) return
                val previous = link
                link = linkProperties
                if (previous != null && previous != linkProperties) changed()
            }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        registration = connectivity to callback
    }

    fun setCloudflarePreference(enabled: Boolean): Boolean {
        val saved = preferences.edit().putBoolean(KEY, enabled).commit()
        if (saved) preference.value = enabled
        return saved
    }

    fun test() = session.test()

    fun configure(builder: OkHttpClient.Builder, preferIpv4: Boolean): OkHttpClient.Builder =
        session.configure(builder, preferIpv4)
}

internal fun OkHttpClient.Builder.withAppDns(preferIpv4: Boolean = false): OkHttpClient.Builder =
    AppDns.configure(this, preferIpv4)
