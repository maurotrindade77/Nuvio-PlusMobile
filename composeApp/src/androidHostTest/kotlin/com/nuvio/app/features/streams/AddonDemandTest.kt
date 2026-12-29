package com.nuvio.app.features.streams

import android.app.Application
import com.nuvio.app.core.sync.ContentDiagnostics
import com.nuvio.app.features.addons.*
import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import com.nuvio.app.features.search.SearchRepository
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import okhttp3.mockwebserver.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AddonDemandTest {
    private fun server(
        payload: String,
        cache: String = "no-store",
        waitMs: Long = 0,
    ): MockWebServer {
        val s = MockWebServer()
        s.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse()
                        .setHeader("Cache-Control", cache)
                        .setBody(payload)
                        .setBodyDelay(waitMs, TimeUnit.MILLISECONDS)
            }
        s.start()
        return s
    }

    @Test
    fun nextEpisodeAndCacheDirectives() = runBlocking {
        PlaybackHttpPolicy.initialize(PlaybackHttpMode.AlwaysAllow.name) { true }
        try {
            for (mode in
                listOf(
                    "positive",
                    "empty",
                    "delayed",
                    "fresh",
                    "preferred",
                    "noMatch",
                    "noCache",
                    "expired",
                )) {
                StreamSearchSessions.clear()
                val servers =
                    (1..3).map { no ->
                        val payload =
                            if (mode in listOf("empty", "fresh", "noCache", "expired"))
                                """{"streams":[]}"""
                            else """{"streams":[{"url":"https://media.example.test/$no.mp4"}]}"""
                        server(
                            payload,
                            when (mode) {
                                "fresh" -> "max-age=10"
                                "noCache" -> "no-cache, max-age=10"
                                "expired" -> "max-age=0"
                                else -> "no-store"
                            },
                        )
                    }
                try {
                    val addons =
                        servers.mapIndexed { i, s ->
                            val id = "test$i"
                            InstalledStreamAddonTarget(
                                id,
                                id,
                                AddonManifest(
                                    id = id,
                                    name = id,
                                    description = "",
                                    version = "1",
                                    resources = emptyList(),
                                    types = listOf("series"),
                                    transportUrl = s.url("/manifest.json").toString(),
                                ),
                            )
                        }
                    val targets =
                        StreamSearchTargets(
                            "series",
                            "tt0000001:1:2",
                            1,
                            2,
                            addons,
                            emptyList(),
                            emptyList(),
                            debridConfiguration = "off",
                        )
                    fun fetch(refresh: Boolean = false) =
                        StreamSearchSessions.search(1, targets, refresh)
                    if (mode == "delayed") {
                        servers[0].dispatcher =
                            object : Dispatcher() {
                                override fun dispatch(request: RecordedRequest) =
                                    MockResponse()
                                        .setResponseCode(503)
                                        .setHeader("Retry-After", "60")
                            }
                    }
                    val preference =
                        if (mode in listOf("preferred", "noMatch")) {
                            EpisodePreference("test0") { mode == "preferred" }
                        } else null
                    StreamSearchSessions.search(1, targets, false, preference).toList()
                    val calls = servers.sumOf { it.requestCount }
                    assertEquals(if (mode == "preferred") 1 else 3, calls, mode)
                    assertEquals(3, fetch().toList().size, mode)
                    val expected =
                        when (mode) {
                            "positive",
                            "fresh",
                            "delayed",
                            "noMatch" -> 3
                            "preferred" -> 4
                            else -> 6
                        }
                    assertEquals(expected, servers.sumOf { it.requestCount }, mode)
                    fetch(true).toList()
                    assertEquals(
                        expected + if (mode == "delayed") 2 else 3,
                        servers.sumOf { it.requestCount },
                        mode,
                    )
                } finally {
                    StreamSearchSessions.clear()
                    servers.forEach { it.shutdown() }
                }
            }
        } finally {
            PlaybackHttpPolicy.initialize(null) { false }
        }
    }

    @Test
    fun incrementalSearchOnlyLoadsNewOrChangedCatalogs() = runBlocking {
        val servers =
            List(3) { server("""{"metas":[{"id":"tt0000001","type":"movie","name":"Test"}]}""") }
        try {
            val addons =
                servers.mapIndexed { i, s ->
                    val url = s.url("/manifest.json").toString()
                    val catalogs =
                        listOf("one", "two").map { id ->
                            AddonCatalog(
                                type = "movie",
                                id = id,
                                name = id,
                                extra = listOf(AddonExtraProperty("search", true)),
                            )
                        }
                    ManagedAddon(
                        url,
                        AddonManifest(
                            id = "test$i",
                            name = "T$i",
                            description = "",
                            version = "1",
                            resources = listOf(AddonResource("catalog", listOf("movie"))),
                            types = listOf("movie"),
                            catalogs = catalogs,
                            transportUrl = url,
                        ),
                    )
                }
            suspend fun search(key: String, list: List<ManagedAddon>, expected: Int) {
                SearchRepository.search(key, list)
                val state = withTimeout(8000L) { SearchRepository.uiState.first { !it.isLoading } }
                assertEquals(expected * 2, state.sections.size, state.errorMessage)
                delay(520L)
            }
            for (word in listOf("s", "so", "sol", "sol", "so", "sol")) search(
                word,
                addons.take(2),
                2,
            )
            val paths =
                servers.flatMapIndexed { i, s ->
                    List(s.requestCount) { i to s.takeRequest().path }
                }
            SearchRepository.clear()
            ContentDiagnostics.clear()
            for (i in 1..3) search(
                "lua",
                addons.mapIndexed { n, src ->
                    if (n < i) src else src.copy(manifest = null, isRefreshing = true)
                },
                i,
            )
            val next =
                servers.flatMapIndexed { i, s ->
                    List(s.requestCount - paths.count { it.first == i }) {
                        i to s.takeRequest().path
                    }
                }
            assertEquals(6, next.distinct().size)
            assertEquals(6, next.size)
            assertEquals(6L, ContentDiagnostics.addonStats.value.avoided)
            val updated =
                addons.first().let { it.copy(manifest = it.manifest!!.copy(version = "2")) }
            search("lua", addons.drop(1) + updated, 3)
            assertEquals(8L, ContentDiagnostics.addonStats.value.sent)
            assertEquals(10L, ContentDiagnostics.addonStats.value.avoided)
        } finally {
            SearchRepository.clear()
            servers.forEach { it.shutdown() }
        }
    }

    @Test
    fun disablingAnAddonRevokesItsQueuedEvents() = runBlocking {
        val s = MockWebServer()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        s.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    entered.countDown()
                    release.await(4, TimeUnit.SECONDS)
                    return MockResponse().setBody("{}").setHeader("Cache-Control", "no-store")
                }
            }
        s.start()
        val url = s.url("/manifest.json").toString()
        val installed =
            ManagedAddon(
                url,
                AddonManifest(
                    id = "local",
                    name = "Test",
                    description = "",
                    version = "1",
                    resources = listOf(AddonResource("library", listOf("movie"))),
                    types = listOf("movie"),
                    transportUrl = url,
                ),
            )
        AddonStorage.initialize(RuntimeEnvironment.getApplication())
        AddonRepository.clearLocalState()
        try {
            AddonRepository.installWithTrackingConsent(installed.manifest!!)
            fun notifyItem(i: Int) =
                AddonEventDispatcher.library("movie", "tt000000$i", AddonLibraryAction.WATCHED)
            notifyItem(1)
            check(entered.await(4, TimeUnit.SECONDS))
            notifyItem(2)
            delay(300L)
            assertEquals(1, s.requestCount)
            AddonRepository.setAddonEnabled(url, false)
            notifyItem(3)
            AddonRepository.refreshAddon(url, forceRefresh = true)
            val attempt = runCatching {
                fetchAddonResponseText(s.url("/meta/movie/item.json").toString())
            }
            check(attempt.isFailure)
            AddonRepository.setAddonEnabled(url, true)
            release.countDown()
            delay(800L)
            assertEquals(1, s.requestCount)
        } finally {
            release.countDown()
            AddonRepository.clearLocalState()
            s.shutdown()
        }
    }

    @Test
    fun threeConcurrentPayloadsPerOrigin() = runBlocking {
        server("{}", waitMs = 1800L).use { s ->
            val calls =
                List(4) { i ->
                    async(Dispatchers.IO) {
                        fetchAddonResponseText(s.url("/meta/movie/id$i.json").toString())
                    }
                }
            withTimeout(6000L) { while (s.requestCount < 1) delay(10) }
            delay(650L)
            assertEquals(3, s.requestCount)
            calls.awaitAll()
            assertEquals(4, s.requestCount)
        }
    }

    @Test
    fun abandonedQueuesDoNotReachTheServer() = runBlocking {
        PlaybackHttpPolicy.initialize(PlaybackHttpMode.AlwaysAllow.name) { true }
        try {
            server(
                    """{"streams":[{"url":"https://media.example.test/sample.mp4"}]}""",
                    waitMs = 80L,
                )
                .use { s ->
                    val addons =
                        (1..6).map { index ->
                            val id = "test$index"
                            InstalledStreamAddonTarget(
                                id,
                                id,
                                AddonManifest(
                                    id = id,
                                    name = id,
                                    description = "",
                                    version = "1",
                                    resources = emptyList(),
                                    types = listOf("series"),
                                    transportUrl = s.url("/inst$index/manifest.json").toString(),
                                ),
                            )
                        }
                    val targets =
                        StreamSearchTargets(
                            "series",
                            "tt0000001:1:3",
                            1,
                            3,
                            addons,
                            emptyList(),
                            emptyList(),
                            debridConfiguration = "off",
                        )
                    val first =
                        StreamSearchSessions.search(1, targets, false).first()
                            as StreamLoadCompletion.Addon
                    check(first.group.streams.isNotEmpty())

                    delay(1800L)
                    assertEquals(4, s.requestCount)
                    val replay = StreamSearchSessions.search(1, targets, false).toList()
                    assertEquals(6, replay.size)
                }
        } finally {
            StreamSearchSessions.clear()
            PlaybackHttpPolicy.initialize(null) { false }
        }
    }
}
