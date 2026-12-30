package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import java.io.File
import java.net.Proxy
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36])
class DownloadRedirectTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context get() = RuntimeEnvironment.getApplication()

    private fun tls(server: MockWebServer): OkHttpClient {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        return downloadHttpClient.newBuilder().proxy(Proxy.NO_PROXY)
            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
    }

    @Test fun upgradeWithRelativeHopPreservesRangeButDropsSecrets(): Unit = runBlocking {
        MockWebServer().use { clear ->
            MockWebServer().use { secure ->
                val client = tls(secure)
                clear.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "next"))
                clear.enqueue(MockResponse().setResponseCode(302).setHeader("Location", secure.url("/clip?sig=test")))
                val clip = testClip()
                secure.enqueue(MockResponse().setResponseCode(206)
                    .setHeader("ETag", "\"v1\"")
                    .setHeader("Content-Range", "bytes 15-${clip.lastIndex}/${clip.size}")
                    .setBody(okio.Buffer().write(clip, 15, clip.size - 15)))
                val directory = temporary.newFolder()
                val headers = mapOf("Authorization" to "secret", "Cookie" to "private", "Referer" to "private", "X-Key" to "private")
                val item = downloadItem(clear.url("/a/link").toString()).copy(sourceHeaders = headers)
                File(directory, "${item.fileName}.part").writeBytes(clip.copyOf(15))
                val actual = transferAndroidDownload(item, directory, "\"v1\"", client,
                    onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                assertContentEquals(clip, actual.readBytes())
                assertEquals(2, clear.requestCount)
                assertEquals(1, secure.requestCount)
                assertEquals("/a/link", clear.takeRequest().path)
                val relative = clear.takeRequest()
                assertEquals("/a/next", relative.path)
                assertEquals("secret", relative.getHeader("Authorization"))
                val final = secure.takeRequest()
                assertEquals("/clip?sig=test", final.path)
                assertEquals("bytes=15-", final.getHeader("Range"))
                assertEquals("\"v1\"", final.getHeader("If-Range"))
                headers.keys.forEach { assertNull(final.getHeader(it)) }
            }
        }
    }

    @Test fun downgradeHonorsSavedHttpChoiceAndItemConsent(): Unit = runBlocking {
        val saved = PlaybackHttpPolicy.state.value.mode
        try {
            MockWebServer().use { secure ->
                MockWebServer().use { clear ->
                    val client = tls(secure)
                    val original = downloadItem(secure.url("/media").toString())
                    for (mode in PlaybackHttpMode.entries) {
                        PlaybackHttpPolicy.initialize(mode.name) { true }
                        for (approve in listOf(false, true)) {
                            secure.enqueue(MockResponse().setResponseCode(302).setHeader("Location", clear.url("/direct")))
                            val count = clear.requestCount
                            suspend fun transfer() = transferAndroidDownload(
                                original.copy(httpConsent = approve), temporary.newFolder(), null, client,
                                onHeaders = { _, _ -> }, onProgress = { _, _ -> },
                            )
                            if (mode == PlaybackHttpMode.AlwaysAllow || (mode == PlaybackHttpMode.Ask && approve)) {
                                clear.enqueue(videoResponse())
                                assertContentEquals(testClip(), transfer().readBytes())
                                assertEquals(count + 1, clear.requestCount)
                                assertNull(clear.takeRequest().getHeader("Authorization"))
                            } else {
                                val failure = assertFailsWith<DownloadRedirectException> { transfer() }
                                assertEquals(DownloadRedirectException.Reason.Insecure, failure.reason)
                                assertFalse(shouldRetryAndroidDownload(failure, 0))
                                assertEquals(count, clear.requestCount)
                            }
                        }
                    }
                }
            }
        } finally {
            PlaybackHttpPolicy.initialize(saved.name) { true }
        }
    }

    @Test fun rejectsMissingInvalidAndLoopingRedirectsWithoutRetryingOrPoisoningQueue(): Unit = runBlocking {
        val scheduler = AndroidDownloadScheduler(context)
        MockWebServer().use { server ->
            val locations = listOf(null, "", "ftp://bad.invalid/v", "http://user:key@bad.invalid", "/link#repeat")
            locations.forEachIndexed { index, location ->
                server.enqueue(MockResponse().setResponseCode(302).apply {
                    if (location != null) setHeader("Location", location)
                })
                val item = downloadItem(server.url("/link").toString(), "bad$index").copy(fileName = "bad$index.mp4")
                assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
                val result = assertNotNull(scheduler.store.get(item.fileName)).item
                assertEquals(DownloadStatus.Failed, result.status)
                assertEquals(0, result.downloadedBytes)
                assertFalse(result.errorMessage.orEmpty().contains("key"))
                assertNotEquals("HTTP 302", result.errorMessage)
            }
            server.enqueue(videoResponse())
            val next = downloadItem(server.url("/ok").toString(), "other")
            assertFalse(scheduler.execute(scheduler.store.begin(next)) {})
            assertEquals(DownloadStatus.Completed, scheduler.store.get(next.fileName)?.item?.status)
            assertEquals(locations.size + 1, server.requestCount)
        }
    }

    @Test fun retryAfterReleasesSlotAndStopsAtDeadlineBeforeAnotherRequest(): Unit = runBlocking {
        val scheduler = AndroidDownloadScheduler(context)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/clip").setHeader("Retry-After", "90"))
            val item = downloadItem(server.url("/link").toString())
            val transfer = scheduler.store.begin(item)
            assertEquals(DownloadStage.Queued, transfer.item.stage)
            assertTrue(scheduler.execute(transfer) {})
            val wait = assertNotNull(scheduler.store.get(item.fileName))
            assertEquals(DownloadStage.ServerWait, wait.item.stage)
            assertEquals(1, wait.retryCount)
            assertTrue(scheduler.execute(wait) {})
            assertEquals(1, scheduler.store.get(item.fileName)?.retryCount)
            assertEquals(1, server.requestCount)
            assertFalse(shouldRetryAndroidDownload(DownloadDeferred(receivedRedirect = true), 4))
            // A second host remains available despite the first host's backoff.
            server.enqueue(videoResponse())
            val next = downloadItem(server.url("/ok").newBuilder().host("127.0.0.1").build().toString(), "other")
                .copy(fileName = "other.mp4")
            assertFalse(scheduler.execute(scheduler.store.begin(next)) {})
            assertEquals(DownloadStatus.Completed, scheduler.store.get(next.fileName)?.item?.status)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun newTitlesGetTheirOwnRedirectsEvenAfterAnEarlier302Failure(): Unit = runBlocking {
        val scheduler = AndroidDownloadScheduler(context)
        MockWebServer().use { origin ->
            MockWebServer().use { cdn ->
                origin.enqueue(MockResponse().setResponseCode(302)) // no destination
                origin.enqueue(MockResponse().setResponseCode(302).setHeader("Location", cdn.url("/movie.mp4")))
                origin.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/episode.mp4"))
                origin.enqueue(videoResponse())
                cdn.enqueue(videoResponse())

                suspend fun download(id: String, episode: Boolean = false): DownloadItem {
                    val item = downloadItem(origin.url("/$id").toString(), id).copy(
                        parentMetaId = id, videoId = id, fileName = "$id.mp4",
                        contentType = if (episode) "series" else "movie",
                        seasonNumber = if (episode) 2 else null, episodeNumber = if (episode) 1 else null,
                        offlineLanguage = "",
                    )
                    val transfer = scheduler.store.begin(item)
                    assertNull(transfer.item.errorMessage)
                    assertFalse(scheduler.execute(transfer) {})
                    return assertNotNull(scheduler.store.get(item.fileName)).item
                }

                val first = download("old", episode = true)
                assertEquals(DownloadStatus.Failed, first.status)
                assertEquals(0L, first.downloadedBytes)
                for (fresh in listOf(download("new-film"), download("new-series", episode = true))) {
                    assertEquals(DownloadStatus.Completed, fresh.status)
                    assertNull(fresh.errorMessage)
                    assertContentEquals(testClip(), File(scheduler.directory, fresh.fileName).readBytes())
                }
                assertEquals(4, origin.requestCount)
                assertEquals(listOf("/old", "/new-film", "/new-series", "/episode.mp4"),
                    List(4) { origin.takeRequest().path })
                assertEquals(1, cdn.requestCount)
                val request = cdn.takeRequest()
                assertEquals("/movie.mp4", request.path)
                assertNull(request.getHeader("Authorization"))
            }
        }
    }
}
