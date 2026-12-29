package com.nuvio.app.features.details

import android.app.Application
import com.nuvio.app.core.sync.ContentDiagnostics
import com.nuvio.app.core.sync.MetadataOutcome
import com.nuvio.app.features.addons.*
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class MetadataRecoveryTest {
    private val id = "tt0000001"
    private val storageId
        get() = ProfileRepository.activeProfileId

    private class Source(
        val key: String,
        val episode: Boolean,
        val wait: Boolean = false,
        val minimal: Boolean = false,
        val mode: String = "",
    ) {
        val calls = AtomicInteger()
        val gate = CountDownLatch(if (wait) 1 else 0)
        val server = MockWebServer()

        init {
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        fun ok(s: String) =
                            MockResponse().setHeader("Cache-Control", "no-store").setBody(s)
                        if (request.path == "/manifest.json") {
                            gate.await(6, TimeUnit.SECONDS)
                            return ok(
                                """{"id":"$key","name":"$key","version":"1","types":["series","movie"],"resources":["meta"]}"""
                            )
                        }
                        if (calls.incrementAndGet() == 1 && key == "B") {
                            if (mode == "limited")
                                return MockResponse().setResponseCode(429).setHeader("Retry-After", "6")
                            if (mode == "denied") return MockResponse().setResponseCode(403)
                            if (mode == "unavailable")
                                return MockResponse()
                                    .setResponseCode(503)
                                    .setHeader("Retry-After", "1")
                            if (mode == "delay11") Thread.sleep(11000)
                            if (mode == "delay6") Thread.sleep(6000)
                        }
                        val type = if (request.path!!.contains("/movie/")) "movie" else "series"
                        if (minimal)
                            return ok("""{"meta":{"id":"tt0000001","type":"movie","name":"A"}}""")
                        val videos =
                            if (episode && type == "series")
                                """{"id":"tt0000001:1:1","title":"Piloto","season":1,"episode":1},{"id":"tt0000001:2:1","title":"Volta","season":2,"episode":1}"""
                            else ""
                        return ok(
                            """{"meta":{"id":"tt0000001","type":"$type","name":"$key","description":"Sinopse $key","status":"Returning Series","videos":[$videos]}}"""
                        )
                    }
                }
            server.start()
        }

        val url
            get() = server.url("/manifest.json").toString()

        fun stop() {
            gate.countDown()
            server.shutdown()
        }
    }

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(Dispatchers.Default)
        val ctx = RuntimeEnvironment.getApplication()
        AddonStorage.initialize(ctx)
        TmdbSettingsRepository.setEnabled(false)
        MetaDetailsRepository.clear()
        ContentDiagnostics.clear()
        AddonRepository.clearLocalState()
    }

    @AfterTest
    fun cleanup() {
        MetaDetailsRepository.clear()
        AddonRepository.clearLocalState()
        Dispatchers.resetMain()
    }

    private suspend fun ready(count: Int) {
        withTimeout(10000) {
            AddonRepository.uiState.first { it.addons.count { a -> a.isActive } == count }
        }
    }

    private suspend fun screen(type: String): MetaDetails? {
        MetaDetailsRepository.load(type, id)
        return withTimeout(18000) { MetaDetailsRepository.uiState.first { !it.isLoading } }.meta
    }

    private fun measure(mode: String) = runBlocking {
        val late = mode in listOf("late", "screenLate", "afterWindow")
        val type = if (mode == "movie" || mode == "movieMin") "movie" else "series"
        val a = Source("A", mode == "firstFull", minimal = mode == "movieMin")
        val b = Source("B", true, late, mode = mode)
        try {
            AddonStorage.saveInstalledAddonUrls(storageId, listOf(a.url, b.url))
            if (mode == "disabled" || mode == "enabledLater")
                AddonStorage.saveAddonEnabledStates(storageId, mapOf(b.url to false))
            AddonRepository.initialize()
            ready(if (late || mode == "disabled" || mode == "enabledLater") 1 else 2)
            val release =
                if (late)
                    launch(Dispatchers.IO) {
                        withTimeout(5000) { while (a.calls.get() == 0) delay(10L) }
                        delay(if (mode == "afterWindow") 2900L else 550L)
                        b.gate.countDown()
                    }
                else null
            val start = System.nanoTime()
            val preview =
                if (mode == "delay11")
                    async(Dispatchers.Default) {
                        val partial =
                            withTimeout(3500L) {
                                MetaDetailsRepository.uiState.first {
                                    it.isLoading && it.meta?.description != null
                                }
                            }
                        val ms = (System.nanoTime() - start) / 1000000
                        assertTrue(ms < 3500L)
                        assertEquals("Sinopse A", partial.meta?.description)
                    }
                else null
            val visible =
                mode in listOf("screenLate", "afterWindow", "delay11", "unavailable", "denied")
            val watcher =
                if (visible) launch { MetaDetailsRepository.followVisible(type, id) } else null
            val initial = if (visible) screen(type) else MetaDetailsRepository.fetch(type, id)
            preview?.await()
            release?.join()
            if (mode == "enabledLater") AddonRepository.setAddonEnabled(b.url, true)
            if (mode != "disabled") ready(2)
            if (mode in listOf("unavailable", "afterWindow")) {
                assertTrue(initial?.videos.isNullOrEmpty())
                withTimeout(8500L) {
                    MetaDetailsRepository.uiState.first {
                        !it.isLoading && it.meta?.videos?.size == 2
                    }
                }
            }
            if (mode == "denied" || mode == "delay6") delay(5300L)
            watcher?.cancelAndJoin()
            val reopened = screen(type)
            val firstPair = listOf(a.calls.get(), b.calls.get())
            val outcomes = ContentDiagnostics.metadata.value.map { it.outcome }
            if (mode == "unavailable") {
                assertTrue(MetadataOutcome.Unavailable in outcomes)
                assertTrue(MetadataOutcome.Recovered in outcomes)
            }
            if (mode == "denied") assertTrue(MetadataOutcome.Unauthorized in outcomes)
            if (mode == "delay6") assertTrue(MetadataOutcome.Timeout in outcomes)
            MetaDetailsRepository.clear()
            val control = screen(type)
            fun count(meta: MetaDetails?) = meta?.groupedEpisodesForDisplay()?.size
            val expectedSecond =
                when (mode) {
                    "movie",
                    "firstFull",
                    "disabled" -> 0
                    "delay6",
                    "unavailable" -> 2
                    else -> 1
                }
            assertEquals(listOf(1, expectedSecond), firstPair)
            if (type == "series" && mode !in listOf("disabled", "denied"))
                assertEquals(2, count(reopened))
            if (mode == "movieMin") {
                assertEquals("A", reopened?.name)
                assertEquals("Sinopse B", reopened?.description)
                return@runBlocking
            }
            assertEquals("Sinopse A", initial?.description)
            assertEquals("Sinopse A", reopened?.description)
            if (type == "series" && mode !in listOf("disabled", "denied"))
                assertEquals(2, count(control))
            if (mode == "disabled" || mode == "firstFull" || mode == "movie")
                assertEquals(0, b.calls.get())
            if (mode == "ready") assertEquals(2, count(initial))
        } finally {
            a.stop()
            b.stop()
        }
    }

    @Test
    fun soleProviderRespectsItsOwnDeadlineAndRecoversOnScreen() = runBlocking {
        val source = Source("B", true, mode = "limited")
        val started = System.nanoTime()
        var watcher: Job? = null
        try {
            AddonStorage.saveInstalledAddonUrls(storageId, listOf(source.url))
            AddonRepository.initialize()
            ready(1)
            watcher = launch { MetaDetailsRepository.followVisible("series", id) }
            withTimeout(12_000L) {
                MetaDetailsRepository.uiState.first { !it.isLoading && it.meta?.videos?.size == 2 }
            }
            assertTrue((System.nanoTime() - started) / 1_000_000 >= 6_000)
            assertEquals(2, source.calls.get())
            assertTrue(ContentDiagnostics.metadata.value.any { it.outcome == MetadataOutcome.Limited })
            assertEquals(0L, ContentDiagnostics.addonStats.value.deferred)
        } finally {
            watcher?.cancelAndJoin()
            source.stop()
        }
    }

    @Test
    fun leavingBeforeManifestArrivesCancelsTheLookup() = runBlocking {
        val source = Source("B", true, wait = true)
        val watcher = launch(start = CoroutineStart.LAZY) { MetaDetailsRepository.followVisible("series", id) }
        try {
            AddonStorage.saveInstalledAddonUrls(storageId, listOf(source.url))
            AddonRepository.initialize()
            watcher.start()
            withTimeout(2_000L) { MetaDetailsRepository.uiState.first { it.isLoading } }
            watcher.cancelAndJoin()
            source.gate.countDown()
            ready(1)
            assertFalse(MetaDetailsRepository.uiState.value.isLoading)
            assertEquals(0, source.calls.get())
            assertEquals(2, screen("series")?.videos?.size)
            assertEquals(1, source.calls.get())
        } finally {
            watcher.cancelAndJoin()
            source.stop()
        }
    }

    @Test fun bothReady() = measure("ready")

    @Test fun providerArrivesLate() = measure("late")

    @Test fun lateManifestCompletesWithoutReopening() = measure("afterWindow")

    @Test fun openedDirectly() = measure("screenLate")

    @Test fun usableFirst() = measure("firstFull")

    @Test fun disabledProvider() = measure("disabled")

    @Test fun enabledAfterFetch() = measure("enabledLater")

    @Test fun minimalMovie() = measure("movieMin")

    @Test fun slowScreen() = measure("delay11")

    @Test fun slowBackground() = measure("delay6")

    @Test fun noRetryOnRefusal() = measure("denied")

    @Test fun serverRecovers() = measure("unavailable")

    @Test fun movie() = measure("movie")
}
