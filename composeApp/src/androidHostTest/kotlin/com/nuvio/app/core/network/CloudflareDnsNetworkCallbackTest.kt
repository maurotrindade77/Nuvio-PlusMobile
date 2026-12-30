package com.nuvio.app.core.network

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.net.ConnectException
import java.net.UnknownHostException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowSystemClock
import org.xbill.DNS.Message
import org.xbill.DNS.Rcode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CloudflareDnsNetworkCallbackTest {
    private fun capabilities(validated: Boolean) = mockk<NetworkCapabilities> {
        every { hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) } returns validated
    }

    @Test fun sameNetworkRevalidationClearsTransportFailuresButPreservesDnsAnswers() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(ConnectivityManager::class.java)!!
        val preferences = context.getSharedPreferences("app_network", Context.MODE_PRIVATE)
        preferences.edit().putBoolean("cloudflare_doh", true).commit()
        val requests = AtomicInteger()
        val offline = capabilities(false)
        val online = capabilities(true)
        AppDns.initialize(context, now = { 0L }) {
            CloudflareDns(now = { 0L }, send = { _, query, _, _ ->
                requests.incrementAndGet()
                if (!AppDns.internetValidated.value) throw ConnectException()
                val missing = Message(query).question.name.toString() == "missing.example."
                dnsReply(query, code = if (missing) Rcode.NXDOMAIN else Rcode.NOERROR)
            })
        }
        try {
            val dns = OkHttpClient.Builder().withAppDns().build().dns
            val callback = shadowOf(manager).networkCallbacks.single()
            val wifi = ShadowNetwork.newInstance(803)
            callback.onAvailable(wifi)
            callback.onCapabilitiesChanged(wifi, online)
            val generation = AppDns.networkChanges.value
            fun checkAnswers() {
                assertEquals(2, dns.lookup("present.example").size)
                assertThrows(UnknownHostException::class.java) { dns.lookup("missing.example") }
            }
            checkAnswers()
            assertEquals(4, requests.get())
            callback.onCapabilitiesChanged(wifi, offline)
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("video.example") }
            callback.onCapabilitiesChanged(ShadowNetwork.newInstance(804), online)
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("video.example") }
            assertEquals(12, requests.get())
            callback.onCapabilitiesChanged(wifi, online)
            assertEquals(generation, AppDns.networkChanges.value)
            checkAnswers()
            assertEquals(12, requests.get())
            assertEquals(2, dns.lookup("video.example").size)
            assertEquals(14, requests.get())
        } finally {
            preferences.edit().remove("cloudflare_doh").commit()
            AppDns.initialize(context)
        }
    }

    @Test fun elapsedRealtimeExpiresPositiveAndNegativeAnswersDuringDeepSleep() {
        val requests = AtomicInteger()
        val clock = SystemClock::elapsedRealtime
        val session = AppDns.Session(
            cloudflareEnabled = true,
            now = clock,
            createResolver = {
                CloudflareDns(now = clock, send = { _, query, _, _ ->
                    requests.incrementAndGet()
                    val negative = Message(query).question.name.toString() == "missing.example."
                    dnsReply(query, code = if (negative) Rcode.NXDOMAIN else Rcode.NOERROR, ttl = 3, soaMinimum = 3)
                })
            },
        )
        fun lookups() {
            assertEquals(2, session.dns.lookup("present.example").size)
            assertThrows(UnknownHostException::class.java) { session.dns.lookup("missing.example") }
        }
        try {
            lookups()
            lookups()
            assertEquals(4, requests.get())
            val uptime = SystemClock.uptimeMillis()
            ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(2))
            assertEquals(uptime, SystemClock.uptimeMillis())
            lookups()
            assertEquals(8, requests.get())
        } finally {
            session.close()
        }
    }

    @Test fun reinitializationReplacesTheCallbackAndOldNetworkEventsAreIgnoredInDefaultMode() {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(ConnectivityManager::class.java)!!
        val shadow = shadowOf(manager)
        val preferences = context.getSharedPreferences("app_network", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        AppDns.initialize(context)
        val previous = shadow.networkCallbacks.single()
        AppDns.initialize(context, now = ::dnsMonotonicMillis) {
            CloudflareDns(send = { _, query, _, _ ->
                started.countDown()
                assertTrue(release.await(3, TimeUnit.SECONDS))
                dnsReply(query)
            })
        }
        val callback = shadow.networkCallbacks.single()
        assertNotSame(previous, callback)
        val oldNetwork = ShadowNetwork.newInstance(801)
        val newNetwork = ShadowNetwork.newInstance(802)
        try {
            callback.onAvailable(oldNetwork)
            callback.onAvailable(newNetwork)
            val online = capabilities(true)
            val offline = capabilities(false)
            callback.onCapabilitiesChanged(newNetwork, offline)
            callback.onCapabilitiesChanged(oldNetwork, online)
            assertEquals(false, AppDns.internetValidated.value)
            val generation = AppDns.networkChanges.value
            callback.onCapabilitiesChanged(newNetwork, online)
            assertEquals(true, AppDns.internetValidated.value)
            callback.onCapabilitiesChanged(newNetwork, offline)
            assertEquals(false, AppDns.internetValidated.value)
            callback.onCapabilitiesChanged(newNetwork, online)
            assertEquals(generation, AppDns.networkChanges.value)
            AppDns.test()
            assertTrue(started.await(2, TimeUnit.SECONDS))
            previous.onAvailable(oldNetwork)
            callback.onLost(oldNetwork)
            assertEquals(generation, AppDns.networkChanges.value)
            assertTrue(AppDns.internetValidated.value)
            callback.onLinkPropertiesChanged(oldNetwork, LinkProperties())
            assertEquals(DnsDiagnostic.Phase.RUNNING, AppDns.diagnostic.value.phase)
            val first = LinkProperties().apply { interfaceName = "first" }
            val changed = LinkProperties().apply { interfaceName = "changed" }
            callback.onLinkPropertiesChanged(newNetwork, first)
            assertEquals(DnsDiagnostic.Phase.RUNNING, AppDns.diagnostic.value.phase)
            callback.onLinkPropertiesChanged(newNetwork, changed)
            assertEquals(DnsDiagnostic.Phase.NETWORK_CHANGED, AppDns.diagnostic.value.phase)
        } finally {
            release.countDown()
            AppDns.initialize(context)
        }
    }
}
