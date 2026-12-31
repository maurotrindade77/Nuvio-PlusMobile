package com.nuvio.app.features.home

import android.app.Application
import com.nuvio.app.features.addons.AddonManifestParser
import com.nuvio.app.features.addons.ManagedAddon
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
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
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/** Same HTTP safeguards and payloads. Only the Home scheduling code differs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeComparisonTest {
    @Test
    fun compareHomeSchedulers() = runBlocking {
        HomeCatalogSettingsStorage.initialize(RuntimeEnvironment.getApplication())
        for (iteration in 0..2) {
            for (baseline in listOf(iteration % 2 == 0, iteration % 2 != 0)) {
                compare(baseline, iteration, "single", 12, 1)
                compare(baseline, iteration, "split", 12, 3)
                compare(baseline, iteration, "slow", 8, 2)
                compare(baseline, iteration, "busy", 12, 2)
            }
        }
    }

    private suspend fun compare(baseline: Boolean, iteration: Int, scenario: String, size: Int, origins: Int) {
        HomeRepository.clear()
        Beta29R2HomeRepository.clear()
        HomeCatalogSettingsRepository.clearLocalState()
        val servers = List(origins) {
            MockWebServer().apply {
                dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val id = request.path!!.substringAfterLast('/').substringBefore('.')
                        val wait = if (scenario == "slow" && id == "4") 1300L else 60L
                        return MockResponse().setHeader("Cache-Control", "no-store")
                            .setBody("""{"metas":[{"id":"item$id","type":"movie","name":"Result $id"}]}""")
                            .setBodyDelay(wait, TimeUnit.MILLISECONDS)
                    }
                }
                start()
            }
        }
        try {
            val definitions = (1..size).map { n ->
                val server = if (scenario == "busy") (n - 1) / 8 else (n - 1) % origins
                val url = servers[server].url("/manifest.json").toString()
                HomeCatalogDefinition("test$n", "Test$n", "Test$n", "Test", url, "movie", "$n", false, "fixed")
            }
            val addons = servers.mapIndexed { index, server ->
                val url = server.url("/manifest.json").toString()
                val catalogs = definitions.filter { it.manifestUrl == url }.joinToString(",") {
                    """{"type":"movie","id":"${it.catalogId}"}"""
                }
                val manifest = AddonManifestParser.parse(
                    url, """{"id":"test$index","name":"Test","version":"1","types":["movie"],"resources":["catalog"],"catalogs":[$catalogs]}""",
                )
                ManagedAddon(url, manifest)
            }
            HomeCatalogSettingsRepository.syncCatalogs(addons, definitions)
            val state = if (baseline) Beta29R2HomeRepository.uiState else HomeRepository.uiState
            val start = System.nanoTime()
            fun elapsed() = (System.nanoTime() - start) / 1_000_000L
            if (baseline) Beta29R2HomeRepository.refresh(addons, definitions = definitions)
            else HomeRepository.refresh(addons, definitions = definitions)
            var first = -1L
            val initial = withTimeout(30_000) {
                state.onEach { if (it.sections.isNotEmpty() && first < 0) first = elapsed() }.first { !it.isLoading }
            }
            val initialMs = elapsed()
            assertEquals(4, initial.sections.size)
            definitions.drop(4).forEach {
                if (baseline) Beta29R2HomeRepository.requestCatalog(it.key) else HomeRepository.requestCatalog(it.key)
            }
            val otherKeys = definitions.drop(8).map { it.key }
            var other = -1L
            val complete = withTimeout(30_000) {
                state.onEach { current ->
                    if (scenario == "busy" && other < 0 && current.sections.any { it.key in otherKeys }) {
                        other = elapsed()
                    }
                }.first { !it.isLoading && it.sections.size == size }
            }
            val total = elapsed()
            assertEquals(definitions.map { it.key }, complete.sections.map { it.key })
            assertEquals(size, servers.sumOf { it.requestCount })
            val version = if (baseline) 189 else 190
            println("HOME_PAIR $scenario,$iteration,$version,$first,$initialMs,${initial.sections.size},$total,$size,$other")
        } finally {
            HomeRepository.clear()
            Beta29R2HomeRepository.clear()
            servers.forEach { it.shutdown() }
        }
    }
}
