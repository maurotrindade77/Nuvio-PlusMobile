package com.nuvio.app.features.player

import android.app.Application
import android.net.Uri
import androidx.media3.datasource.DataSpec
import com.nuvio.app.core.auth.findCause
import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaybackHttpCompatibilityTest {
    @Test fun trialPackageUsesPersonalDefaultOnlyOnCleanInstall() {
        for (version in 10..33) {
            val name = "com.nuvio.plus.performance.beta$version"
            assertEquals(PlaybackHttpMode.AlwaysAllow, initialHttpMode(name), name)
        }
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.other"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta25.other"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta26.other"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta27.other"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta28.other"))
        assertEquals(PlaybackHttpMode.AlwaysAllow, initialHttpMode("com.nuvio.plus.performance.beta28r2"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta28r2.other"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta29.other"))
        assertEquals(PlaybackHttpMode.AlwaysAllow, initialHttpMode("com.nuvio.plus.performance.beta29r2"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta29r2.other"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta30.other"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta31.other"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta32.other"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta33.other"))
        assertEquals(PlaybackHttpMode.Ask, initialHttpMode("com.nuvio.plus.performance.beta34"))
    }

    @Test
    fun currentTrialPreservesExplicitHttpChoices() {
        // Also check the package selected by Actions before it builds and signs the trial.
        val trial = System.getenv("TRIAL_PACKAGE") ?: "com.nuvio.plus.performance.beta33"
        val mode = initialHttpMode(trial)
        assertEquals(PlaybackHttpMode.AlwaysAllow, mode, trial)
        for (saved in listOf(PlaybackHttpMode.Ask, PlaybackHttpMode.Block)) {
            val preference = PlaybackHttpPreference()
            preference.initialize(saved.name, mode) { true }
            assertEquals(saved, preference.state.value.mode)
        }
    }

    @Test
    fun personalDefaultIsImmediateAndExplicitChoiceSurvivesFailedWrite() = runBlocking {
        val preference = PlaybackHttpPreference()
        preference.initialize(null, PlaybackHttpMode.AlwaysAllow) { true }
        assertEquals(PlaybackHttpMode.AlwaysAllow, preference.state.value.mode)
        for (mode in listOf(PlaybackHttpMode.Ask, PlaybackHttpMode.Block)) {
            preference.initialize(mode.name, PlaybackHttpMode.AlwaysAllow) { false }
            assertFalse(preference.save(PlaybackHttpMode.AlwaysAllow))
            assertEquals(mode, preference.state.value.mode)
        }
    }

    @Test
    fun autoRoutesRemoteMediaThroughScopedTransportAndRespectsExplicitMpv() {
        fun resolve(engine: AndroidPlaybackEngine, uri: String) =
            resolveAutoPlaybackEngine(engine, "mal:8", null, null, null, null, emptyList(), null, uri)
        assertEquals(AndroidPlaybackEngine.Libmpv, resolve(AndroidPlaybackEngine.Auto, "https://media.test/file"))
        assertEquals(AndroidPlaybackEngine.ExoPlayer, resolve(AndroidPlaybackEngine.Auto, "https://media.test/file.mpd"))
        assertEquals(AndroidPlaybackEngine.Libmpv, resolve(AndroidPlaybackEngine.Auto, "file:///movie.mkv"))
        assertNull(resolve(AndroidPlaybackEngine.Libmpv, "https://media.test/file"))
    }

    @Test
    fun sourcePluginDropsCredentialsAndBodyOnRedirectAndRejectsStalePolicies() = runBlocking {
        MockWebServer().use { origin ->
            MockWebServer().use { cdn ->
                origin.enqueue(MockResponse().setResponseCode(303).addHeader("Location", cdn.url("/path")))
                cdn.enqueue(MockResponse().setBody("resolved"))
                val policy = PlaybackHttpPolicy.state.value
                suspend fun resolve(config: PlaybackHttpConfiguration) = withContext(PlaybackSourceRequest(config)) {
                    httpRequestRaw("POST", origin.url("/scraper").toString(), mapOf(
                        "Cookie" to "synthetic", "Authorization" to "synthetic", "X-Provider" to "synthetic",
                    ), "payload")
                }
                assertEquals("resolved", resolve(policy).body)
                val request = requireNotNull(cdn.takeRequest(3, TimeUnit.SECONDS))
                assertEquals("GET", request.method)
                assertEquals(0L, request.bodySize)
                for (key in listOf("Authorization", "Cookie", "X-Provider")) assertNull(request.getHeader(key))
                assertFailsWith<IOException> { resolve(policy.copy(revision = policy.revision + 1)) }
                assertEquals(1, origin.requestCount)
            }
        }
    }

    @Test
    fun mpvGlobalHeadersCannotCarryCredentialsBetweenOriginsOrIntoSubtitles() {
        val safe = mapOf("User-Agent" to "Fixture", "Accept" to "video/*")
        val secrets = mapOf(
            "aUtHoRiZaTiOn" to "secret", "Cookie" to "private", "X-Provider" to "private",
            "Referer" to "private", "Origin" to "private", "Range" to "bytes=0-",
            "Accept-Language" to "en\r\nCookie: private",
        )
        assertEquals(safe, nativeMpvHeaders(safe + secrets))
    }

    @Test
    fun redirectsFailClosedAndAlwaysAllowPreservesRangeWithoutForwardingOriginSecrets() {
        for (mode in PlaybackHttpMode.entries) {
            MockWebServer().use { origin ->
                MockWebServer().use { destination ->
                    val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
                    origin.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
                    val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
                    val configuration = PlaybackHttpConfiguration(mode)
                    PlaybackHttpScope(configuration, currentConfiguration = { configuration }).use { scope ->
                        val client = PlayerPlaybackNetworking.probeClient(scope).newBuilder()
                            .proxy(Proxy.NO_PROXY)
                            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                            .build()
                        val request = Request.Builder().url(origin.url("/start?originPrivate=fixture"))
                            .header("Authorization", "Bearer fixture")
                            .header("Cookie", "fixture=value")
                            .header("Referer", origin.url("/sensitive").toString())
                            .header("Range", "bytes=3-9")
                            .build()
                        fun enqueueRedirect() {
                            origin.enqueue(MockResponse().setResponseCode(307).addHeader("Location", destination.url("/media?target=fixture")))
                        }
                        enqueueRedirect()
                        if (mode != PlaybackHttpMode.AlwaysAllow) {
                            val failure = assertFailsWith<MediaTransportException> { client.newCall(request).execute().close() }
                            assertEquals(MediaTransportFailure.InsecureRedirect, failure.reason)
                            assertEquals(mode == PlaybackHttpMode.Ask, failure.requiresConsent)
                            assertEquals(0, destination.requestCount)
                            if (mode == PlaybackHttpMode.Block) continue
                            assertTrue(scope.grantOnce())
                            enqueueRedirect()
                        }
                        destination.enqueue(MockResponse().setResponseCode(206).setBody("abcdefg"))
                        client.newCall(request).execute().use { assertEquals(206, it.code) }
                        val received = requireNotNull(destination.takeRequest(2, TimeUnit.SECONDS))
                        assertEquals("/media?target=fixture", received.path)
                        assertEquals("bytes=3-9", received.getHeader("Range"))
                        assertNull(received.getHeader("Authorization"))
                        assertNull(received.getHeader("Cookie"))
                        assertNull(received.getHeader("Referer"))
                    }
                }
            }
        }
    }

    @Test
    fun media3FactoryChecksLateResourceAndRevocationBeforeOpeningHttp() {
        var configuration = PlaybackHttpConfiguration(PlaybackHttpMode.AlwaysAllow, 1)
        MockWebServer().use { destination ->
            val originUrl = "https://example.test/start"
            val late = DataSpec.Builder().setUri(Uri.parse(destination.url("/segment.ts").toString()))
                .setPosition(3).setLength(3).build()
            val cache = PlaybackHttpScope(configuration, currentConfiguration = { configuration })
            cache.use { scope ->
                val factory = PlayerPlaybackNetworking.createHttpDataSourceFactory(
                    defaultHeaders = mapOf("Authorization" to "Bearer fixture"),
                    sourceUrl = originUrl,
                    httpScope = scope,
                )
                destination.enqueue(MockResponse().setResponseCode(206).setBody("seg"))
                val media = factory.createDataSource()
                try {
                    assertEquals(3L, media.open(late))
                } finally {
                    media.close()
                }
                val request = requireNotNull(destination.takeRequest(2, TimeUnit.SECONDS))
                assertNull(request.getHeader("Authorization"))
                assertEquals("bytes=3-5", request.getHeader("Range"))
                configuration = PlaybackHttpConfiguration(PlaybackHttpMode.Block, 2)
                val failure = assertFailsWith<IOException> { factory.createDataSource().open(late) }
                assertEquals(MediaTransportFailure.Revoked, failure.findCause<MediaTransportException>()?.reason)
                assertEquals(1, destination.requestCount)
            }
        }
    }

    @Test
    fun closingAttemptCancelsAnActiveBodyAndTemporaryConsentIsNeverInherited() = runBlocking {
        val configuration = PlaybackHttpConfiguration(PlaybackHttpMode.Ask)
        MockWebServer().use { destination ->
            destination.enqueue(MockResponse().setBody("abc").setBodyDelay(10, TimeUnit.SECONDS))
            val previous = PlaybackHttpScope(configuration, currentConfiguration = { configuration })
            assertTrue(previous.grantOnce())
            val call = PlayerPlaybackNetworking.probeClient(previous).newCall(
                Request.Builder().url(destination.url("/late")).build(),
            )
            val read = async(Dispatchers.IO) { runCatching { call.readPlaybackResponse { it.body.string() } } }
            requireNotNull(destination.takeRequest(2, TimeUnit.SECONDS))
            previous.close()
            assertTrue(read.await().isFailure)
            assertTrue(call.isCanceled())
            PlaybackHttpScope(configuration, currentConfiguration = { configuration }).use { next ->
                assertTrue(assertFailsWith<MediaTransportException> {
                    next.authorizeDowngrade(MediaTransportFailure.InsecureRedirect)
                }.requiresConsent)
                next.decline()
                assertFalse(next.grantOnce())
            }
            PlaybackHttpScope(configuration, temporaryConsentAllowed = false, currentConfiguration = { configuration }).use {
                assertFalse(it.grantOnce())
                assertFalse(assertFailsWith<MediaTransportException> {
                    it.authorizeDowngrade(MediaTransportFailure.InsecureRedirect)
                }.requiresConsent)
            }
        }
    }

    @Test
    fun savedAlwaysAllowIsRestoredAndFailedWritesPreserveTheEffectiveRevision() = runBlocking {
        var saved: String? = null
        val preference = PlaybackHttpPreference()
        preference.initialize(saved) { saved = it; true }
        assertEquals(PlaybackHttpMode.Ask, preference.state.value.mode)
        assertTrue(preference.save(PlaybackHttpMode.AlwaysAllow))
        val reopened = PlaybackHttpPreference()
        reopened.initialize(saved) { false }
        val restored = reopened.state.value
        assertEquals(PlaybackHttpMode.AlwaysAllow, restored.mode)
        assertFalse(reopened.save(PlaybackHttpMode.Block))
        assertEquals(restored, reopened.state.value)
    }

    @Test
    fun streamAddonTransportAllowsOnlyPersistentApprovalAndStillRequiresValidTls() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val loopback = InetAddress.getByName("127.0.0.1")
        MockWebServer().use { secure ->
            secure.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
            secure.start(loopback, 0)
            MockWebServer().use { cleartext ->
                cleartext.start(loopback, 0)
                for (mode in PlaybackHttpMode.entries) {
                    val config = PlaybackHttpConfiguration(mode)
                    PlaybackHttpScope(config, temporaryConsentAllowed = false, currentConfiguration = { config }).use { scope ->
                        val endpoint = Request.Builder().url(secure.url("/stream/movie/fixture.json")
                            .newBuilder().host("localhost").build()).build()
                        val base = PlayerPlaybackNetworking.addonStreamsClient(scope).newBuilder()
                            .proxy(Proxy.NO_PROXY)
                            .dns { listOf(loopback) }
                            .build()
                        if (mode == PlaybackHttpMode.AlwaysAllow) {
                            assertFailsWith<SSLHandshakeException> { base.newCall(endpoint).execute().close() }
                        }
                        val client = base.newBuilder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
                        secure.enqueue(MockResponse().setResponseCode(302).addHeader("Location", cleartext.url("/stream")))
                        if (mode == PlaybackHttpMode.AlwaysAllow) {
                            cleartext.enqueue(MockResponse().setBody("{\"streams\":[]}"))
                            client.newCall(endpoint).execute().use { assertEquals(200, it.code) }
                        } else {
                            assertFalse(assertFailsWith<MediaTransportException> {
                                client.newCall(endpoint).execute().close()
                            }.requiresConsent)
                            assertEquals(0, cleartext.requestCount)
                        }
                    }
                }
            }
        }
    }
}
