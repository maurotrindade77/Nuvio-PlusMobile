package com.nuvio.app.features.downloads

import android.net.NetworkCapabilities
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.player.SubtitleAddonRequest
import com.nuvio.app.features.player.playbackFrameRate
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.canDownloadVideo
import java.io.File
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36])
class Beta25OfflineVideoTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun rejectsFalseSuccessAndNeverPublishesTheFile(): Unit = runBlocking {
        val invalid = listOf(
            MockResponse().setHeader("Content-Type", "text/html").setBody("<html>Sign in</html>"),
            MockResponse().setHeader("Content-Type", "video/mp4").setBody("""{"error":"expired"}"""),
            MockResponse().setBody("#EXTM3U\n#EXTINF:1,\none.ts"),
            MockResponse().setBody("<MPD type=\"static\"><Period/></MPD>"),
            MockResponse().setResponseCode(204),
            MockResponse().setBody(okio.Buffer().write(testClip().copyOf(100))),
        )
        MockWebServer().use { server ->
            val scheduler = AndroidDownloadScheduler(context)
            invalid.forEachIndexed { index, response ->
                server.enqueue(response)
                val item = downloadItem(server.url("/content?token=secret").toString()).copy(fileName = "bad$index.mp4")
                assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
                val final = assertNotNull(scheduler.store.get(item.fileName)).item
                assertEquals(DownloadStatus.Failed, final.status)
                assertFalse(final.errorMessage.orEmpty().contains("secret"))
                assertFalse(File(scheduler.directory, item.fileName).exists())
                assertNull(final.localFileUri)
            }
            assertEquals(invalid.size, server.requestCount)
        }
    }

    @Test fun mp4AndMkvWithUnknownSizeAreValidatedLocally(): Unit = runBlocking {
        MockWebServer().use { server ->
            val scheduler = AndroidDownloadScheduler(context)
            for (ext in listOf("mp4", "mkv")) {
                server.enqueue(MockResponse().setChunkedBody(okio.Buffer().write(testClip(ext)), 333))
                val item = downloadItem(server.url("/file").toString()).copy(fileName = "title.$ext", offlineLanguage = "")
                assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
                val completed = assertNotNull(scheduler.store.get(item.fileName)).item
                assertEquals(DownloadStatus.Completed, completed.status)
                assertEquals("", completed.sourceUrl)
                assertTrue(completed.sourceHeaders.isEmpty())
                assertContentEquals(testClip(ext), File(scheduler.directory, item.fileName).readBytes())
            }
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun videoFirstAndOneSelectedSubtitleOnly(): Unit = runBlocking {
        for (mode in listOf("403", "pt", "none")) {
            MockWebServer().use { server ->
                server.start()
                val subtitles = (1..6).joinToString(",") {
                    """{"id":"s$it","url":"${server.url("/s$it")}","lang":"por"}"""
                }
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest) = when (request.path) {
                        "/video" -> if (mode == "403") MockResponse().setResponseCode(403) else videoResponse()
                        "/index" -> MockResponse().setBody("""{"subtitles":[$subtitles]}""")
                        else -> MockResponse().setBody("1\n00:00:00,000 --> 00:00:00,900\nLegenda\n\n")
                    }
                }
                val scheduler = AndroidDownloadScheduler(context)
                val item = downloadItem(server.url("/video").toString()).copy(
                    fileName = "episode$mode.mp4", contentType = "series", seasonNumber = 1, episodeNumber = 1,
                    offlineLanguage = if (mode == "none") "" else "pt",
                    subtitleRequests = listOf(SubtitleAddonRequest(server.url("/index").toString(), "test", "test")),
                )
                assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
                val result = assertNotNull(scheduler.store.get(item.fileName)).item
                assertEquals(if (mode == "403") DownloadStatus.Failed else DownloadStatus.Completed, result.status)
                assertEquals(if (mode == "pt") 3 else 1, server.requestCount)
                assertEquals("/video", server.takeRequest().path)
                if (mode == "pt") assertEquals(1, DownloadSubtitles.localSubtitles(result.localFileUri!!).size)
            }
        }
    }

    @Test fun unmeteredAndRevokedProviderAreCheckedBeforeNetwork(): Unit = runBlocking {
        MockWebServer().use { server ->
            val scheduler = AndroidDownloadScheduler(context)
            val manifest = server.url("/manifest.json").toString()
            AddonStorage.saveInstalledAddonUrls(1, listOf(manifest))
            AddonStorage.saveAddonEnabledStates(1, mapOf(manifest to false))
            server.enqueue(videoResponse())
            val item = downloadItem(server.url("/content").toString()).copy(
                providerAddonId = "addon:test:$manifest", addonProfile = 1, unmeteredOnly = true,
            )
            val transfer = scheduler.store.begin(item)
            assertTrue(scheduler.buildJob(transfer).requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            assertFalse(scheduler.execute(transfer) {})
            assertEquals(0, server.requestCount)
            assertEquals(DownloadStatus.Failed, scheduler.store.get(item.fileName)?.item?.status)
        }
    }

    @Test fun retryAfterIsSharedAndSurvivesNewClient() {
        var now = 100_000L
        MockWebServer().use { server ->
            val request = Request.Builder().url(server.url("/get")).build()
            fun fetch() = downloadHttpClient.newBuilder().addNetworkInterceptor(DownloadBackoff(context) { now })
                .build().newCall(request).execute().use { it.code }
            for (status in listOf(503, 429)) {
                server.enqueue(MockResponse().setResponseCode(status).setHeader("Retry-After", "120"))
                server.enqueue(videoResponse())
                assertEquals(status, fetch())
                now += 119_999
                assertFailsWith<DownloadDeferred> { fetch() }
                now++
                assertEquals(200, fetch())
            }
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun differentVersionIsNeverAppended(): Unit = runBlocking {
        val directory = temporary.newFolder()
        val previous = File(directory, "video.mkv.part").apply { writeText("abc") }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206).setBody("def")
                .setHeader("Content-Range", "bytes 3-5/6").setHeader("ETag", "\"b\""))
            assertFailsWith<InvalidOfflineVideo> {
                transferAndroidDownload(downloadItem(server.url("/v").toString()), directory, "\"a\"",
                    onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            assertEquals("abc", previous.readText())
        }
    }

    @Test fun crossOriginRedirectDoesNotForwardCredentials(): Unit = runBlocking {
        MockWebServer().use { target ->
            MockWebServer().use { source ->
                target.enqueue(videoResponse())
                source.enqueue(MockResponse().setResponseCode(302).setHeader("Location", target.url("/v")))
                val item = downloadItem(source.url("/start").toString()).copy(
                    sourceHeaders = mapOf("Authorization" to "secret", "Cookie" to "id=test", "X-Key" to "value"),
                )
                transferAndroidDownload(item, temporary.newFolder(), null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                val redirected = target.takeRequest()
                item.sourceHeaders.keys.forEach { assertNull(redirected.getHeader(it)) }
            }
        }
    }

    @Test fun directFilesAndFramePacing() {
        fun eligible(url: String) = StreamItem(url = url, addonName = "test", addonId = "demo").canDownloadVideo()
        assertTrue(eligible("https://example.org/video.mp4?x=1"))
        assertTrue(eligible("https://example.org/clip.mkv"))
        assertFalse(eligible("https://example.org/clip.M3U8#video"))
        assertFalse(eligible("https://example.org/clip.mpd?session=1"))
        assertEquals(23.976f, playbackFrameRate(23.976, 1.0))
        assertEquals(30f, playbackFrameRate(24.0, 1.25))
        assertEquals(0f, playbackFrameRate(Double.NaN, 1.0))
        assertEquals(0f, playbackFrameRate(60.0, 3.0))
    }
}
