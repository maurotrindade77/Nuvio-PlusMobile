package com.nuvio.app.features.home

import android.app.Application
import com.nuvio.app.core.sync.ContentDiagnostics
import com.nuvio.app.features.addons.AddonManifestParser
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.collection.CollectionRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeLoadingTest {
    @BeforeTest
    fun prepare() {
        HomeCatalogSettingsStorage.initialize(RuntimeEnvironment.getApplication())
        CollectionRepository.clearLocalState()
        reset()
    }

    @AfterTest
    fun reset() {
        HomeRepository.clear()
        HomeCatalogSettingsRepository.clearLocalState()
    }

    private fun addon(server: MockWebServer, id: String, size: Int): ManagedAddon {
        val url = server.url("/manifest.json").toString()
        val catalogs = (1..size).joinToString(",") { """{"type":"movie","id":"$it"}""" }
        val manifest = AddonManifestParser.parse(
            url, """{"id":"$id","name":"Test","version":"1","types":["movie"],"resources":["catalog"],"catalogs":[$catalogs]}""",
        )
        return ManagedAddon(url, manifest)
    }

    private fun row(name: String = "Result") = MockResponse().setHeader("Cache-Control", "no-store")
        .setBody("""{"metas":[{"id":"movie","type":"movie","name":"$name"}]}""")

    private fun load(vararg sources: ManagedAddon, force: Boolean = false) {
        val addons = sources.toList()
        val defs = buildHomeCatalogDefinitions(addons)
        HomeCatalogSettingsRepository.syncCatalogs(addons, defs)
        HomeRepository.refresh(addons, force = force, definitions = defs)
    }

    private suspend fun awaitRows(size: Int) = withTimeout(10_000) {
        HomeRepository.uiState.first { !it.isLoading && it.sections.size == size }
    }

    @Test
    fun lateManifestAndForegroundKeepFreshRows() = runBlocking {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                first.start()
                second.start()
                repeat(8) { first.enqueue(row()) }
                second.enqueue(row())
                val initial = addon(first, "one", 4)
                val late = addon(second, "two", 1)
                load(initial, late.copy(manifest = null, isRefreshing = true))
                awaitRows(4)
                load(initial, late)
                val pending = awaitRows(4)
                assertEquals(setOf("two:movie:1"), pending.pendingCatalogKeys)
                repeat(5) { HomeRepository.requestCatalog("two:movie:1") }
                awaitRows(5)
                repeat(3) { HomeRepository.refreshIfStale() }
                assertEquals(4, first.requestCount)
                assertEquals(1, second.requestCount)
                assertEquals(4, ContentDiagnostics.recent.value.first().reused)
            }
        }
    }

    @Test
    fun readyRowsAndHeroDoNotWaitForFourthResponse() = runBlocking {
        MockWebServer().use { server ->
            val release = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path!!.endsWith("/4.json")) release.await(15, TimeUnit.SECONDS)
                    return row()
                }
            }
            server.start()
            try {
                load(addon(server, "source", 8))
                val partial = withTimeout(10_000) {
                    HomeRepository.uiState.first { it.sections.size == 3 && it.heroItems.isNotEmpty() }
                }
                assertTrue(partial.isLoading)
                assertEquals(listOf("1", "2", "3"), partial.sections.map { it.key.substringAfterLast(':') })
            } finally {
                release.countDown()
            }
            val initial = awaitRows(4)
            assertEquals(4, server.requestCount)
            assertEquals(4, initial.pendingCatalogKeys.size)
            HomeRepository.requestCatalog("source:movie:6")
            val scrolled = awaitRows(5)
            assertEquals("source:movie:6", scrolled.sections.last().key)
            assertEquals(5, server.requestCount)
        }
    }

    @Test
    fun staleContentRemainsWhileRefreshingAndOnError() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(row("Cached"))
            server.enqueue(MockResponse().setResponseCode(500))
            server.enqueue(row("Updated"))
            val source = addon(server, "source", 1)
            load(source)
            awaitRows(1)
            load(source, force = true)
            assertEquals("Cached", HomeRepository.uiState.value.sections.single().items.single().name)
            assertEquals("Cached", awaitRows(1).sections.single().items.single().name)
            HomeRepository.refreshIfStale()
            assertEquals(2, server.requestCount)
            load(source, force = true)
            assertEquals("Updated", awaitRows(1).sections.single().items.single().name)
            assertFalse(isHomeCatalogStale(899_999L, failed = false))
            assertTrue(isHomeCatalogStale(900_000L, failed = false))
            assertFalse(isHomeCatalogStale(59_999L, failed = true))
            assertTrue(isHomeCatalogStale(60_000L, failed = true))
        }
    }

    @Test
    fun emptyFirstPageCannotHideValidDeferredCatalog() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(4) { server.enqueue(MockResponse().setBody("""{"metas":[]}""")) }
            server.enqueue(row())
            load(addon(server, "source", 5))
            val final = awaitRows(1)
            assertEquals("source:movie:5", final.sections.single().key)
            assertTrue(final.pendingCatalogKeys.isEmpty())
        }
    }

    @Test
    fun refreshPreservesInFlightReadAndClearInvalidatesIt() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(row("Old").setBodyDelay(5, TimeUnit.SECONDS))
            server.enqueue(row("New"))
            val source = addon(server, "source", 1)
            load(source)
            assertTrue(server.takeRequest(5, TimeUnit.SECONDS) != null)
            load(source)
            assertTrue(HomeRepository.uiState.value.isLoading)
            HomeRepository.clear()
            assertFalse(HomeRepository.uiState.value.isLoading)
            assertTrue(ContentDiagnostics.recent.value.isEmpty())
            load(source)
            assertEquals("New", awaitRows(1).sections.single().items.single().name)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun busyServerDoesNotOccupyAllFourSlotsOrChangeTheProfileOrder() = runBlocking {
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                val arrivals = java.util.concurrent.CopyOnWriteArrayList<String>()
                fun replies(name: String) = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        arrivals.add(name)
                        return row()
                    }
                }
                a.dispatcher = replies("a")
                b.dispatcher = replies("b")
                load(addon(a, "a", 8), addon(b, "b", 4))
                awaitRows(4)
                (5..8).forEach { HomeRepository.requestCatalog("a:movie:$it") }
                (1..4).forEach { HomeRepository.requestCatalog("b:movie:$it") }
                val all = awaitRows(12)
                assertEquals("b", arrivals[4])
                assertEquals(8, a.requestCount)
                assertEquals(4, b.requestCount)
                assertEquals((1..8).map { "a:movie:$it" } + (1..4).map { "b:movie:$it" },
                    all.sections.map { it.key })
                assertTrue(ContentDiagnostics.serverWaits.value.any { it.homePeakMs > 0 })
            }
        }
    }

    @Test
    fun visibleLoadedRowHasPriorityOnRevalidationWithoutTriggeringExtraReads() = runBlocking {
        val servers = List(5) { MockWebServer().apply { start() } }
        val release = CountDownLatch(1)
        try {
            servers.forEach { it.enqueue(row()) }
            val addons = servers.mapIndexed { index, server -> addon(server, "source$index", 1) }.toTypedArray()
            load(*addons)
            awaitRows(4)
            HomeRepository.requestCatalog("source4:movie:1")
            awaitRows(5)
            HomeRepository.visibleCatalogs(setOf("source4:movie:1"))
            assertEquals(5, servers.sumOf { it.requestCount })
            servers.forEach { server ->
                server.takeRequest()
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        release.await(8, TimeUnit.SECONDS)
                        return row("new")
                    }
                }
            }
            load(*addons, force = true)
            assertTrue(servers.last().takeRequest(4, TimeUnit.SECONDS) != null)
            release.countDown()
            assertTrue(awaitRows(5).sections.all { it.items.single().name == "new" })
            assertEquals(10, servers.sumOf { it.requestCount })
        } finally {
            release.countDown()
            servers.forEach { it.shutdown() }
        }
    }
}
