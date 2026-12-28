package com.nuvio.app.features.streams

import android.app.Application
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LiveChannelCacheTest {
    @Test
    fun returningToTheFirstChannelUsesTheCachedSourceBeforeTheSwitchLimit() = runBlocking {
        StreamSearchSessions.clear()
        PlaybackHttpPolicy.initialize(PlaybackHttpMode.AlwaysAllow.name) { true }
        try {
            MockWebServer().use { server ->
                for (channel in listOf("a", "b", "unexpected")) {
                    server.enqueue(MockResponse().setHeader("Cache-Control", "no-store")
                        .setBody("""{"streams":[{"url":"https://media.example.test/$channel.m3u8"}]}"""))
                }
                val addon = AddonManifest(
                    id = "unit", name = "unit", description = "", version = "1", resources = emptyList(),
                    types = listOf("tv"), transportUrl = server.url("/manifest.json").toString(),
                )
                suspend fun open(id: String) {
                    val targets = StreamSearchTargets(
                        type = "tv", videoId = id, season = null, episode = null,
                        streamAddons = listOf(InstalledStreamAddonTarget("unit", "unit", addon)),
                        serverSources = emptyList(), pluginProviderGroups = emptyList(),
                        debridConfiguration = "off",
                    )
                    val result = withTimeout(15_000) { StreamSearchSessions.search(1, targets, false).toList() }
                    val group = (result.single() as StreamLoadCompletion.Addon).group
                    assertFalse(group.tvDeferred)
                    assertEquals("https://media.example.test/$id.m3u8", group.streams.single().url)
                }
                open("a")
                delay(850)
                open("b")
                open("a")
                assertEquals(2, server.requestCount)
            }
        } finally {
            StreamSearchSessions.clear()
            PlaybackHttpPolicy.initialize(null) { false }
        }
    }
}
