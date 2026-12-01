package com.nuvio.app.core.network

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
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
        private val createResolver: () -> CloudflareDns = { CloudflareDns.create() }
    ) {
        private var resolver: CloudflareDns? = null

        @Synchronized
        private fun resolver(): CloudflareDns =
            resolver ?: createResolver().also { resolver = it }

        val dns: Dns = IPv4FirstDns(
            if (cloudflareEnabled) {
                object : Dns {
                    override fun lookup(hostname: String) = resolver().lookup(hostname)
                }
            } else {
                systemDns
            }
        )

        val diagnostic = DnsDiagnostic(probe = { resolver().probe() })

        fun test() {
            if (cloudflareEnabled) diagnostic.start()
        }

        @Synchronized
        fun networkChanged() {
            resolver?.close()
            resolver = null
            diagnostic.networkChanged()
        }
    }

    // The application initializes this before constructing its HTTP clients.
    @Volatile private var session = Session(cloudflareEnabled = false)
    private val preference = MutableStateFlow(false)
    val requestedCloudflare = preference.asStateFlow()
    val activeCloudflare get() = session.cloudflareEnabled
    val diagnostic get() = session.diagnostic.snapshots

    private val httpClient by lazy { OkHttpClient.Builder().withAppDns().build() }

    fun openConnection(url: String, client: () -> OkHttpClient = { httpClient }): HttpURLConnection {
        val target = URL(url)
        return if (activeCloudflare) DnsHttpConnection(target, client())
        else target.openConnection() as HttpURLConnection
    }

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences("app_network", Context.MODE_PRIVATE)
        val enabled = preferences.getBoolean(KEY, false)
        preference.value = enabled
        session = Session(enabled)
        if (!enabled) return

        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return
        val initialNetwork = connectivity.activeNetwork
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var network = initialNetwork
            private var link = initialNetwork?.let(connectivity::getLinkProperties)

            override fun onAvailable(network: Network) {
                if (this.network == network) return
                this.network = network
                link = null
                session.networkChanged()
            }

            override fun onLost(network: Network) {
                if (this.network != network) return
                this.network = null
                link = null
                session.networkChanged()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (this.network != network) return
                val previous = link
                link = linkProperties
                if (previous != null && previous != linkProperties) session.networkChanged()
            }
        })
    }

    fun setCloudflarePreference(enabled: Boolean): Boolean {
        val saved = preferences.edit().putBoolean(KEY, enabled).commit()
        if (saved) preference.value = enabled
        return saved
    }

    fun test() = session.test()

    fun configure(builder: OkHttpClient.Builder, preferIpv4: Boolean): OkHttpClient.Builder =
        builder.apply {
            if (activeCloudflare) {
                // An HTTP proxy can resolve origin names itself, bypassing OkHttp's DNS.
                dns(session.dns)
                proxy(Proxy.NO_PROXY)
            } else if (preferIpv4) {
                dns(IPv4FirstDns())
            }
        }
}

internal fun OkHttpClient.Builder.withAppDns(preferIpv4: Boolean = false): OkHttpClient.Builder =
    AppDns.configure(this, preferIpv4)
