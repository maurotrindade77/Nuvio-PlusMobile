package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34, 36])
class DownloadCompatibilityTest {
    @get:Rule val temporary = TemporaryFolder()
    private val media = testClip() + ByteArray(1024 * 1024) { (it % 251).toByte() }
    private val tag = "\"stable\""
    private val cut = 256 * 1024
    private fun range(from: Int, through: Int) = MockResponse().setResponseCode(206)
        .setHeader("ETag", tag).setHeader("Content-Range", "bytes $from-$through/${media.size}")
        .setBody(Buffer().write(media, from, through - from + 1))

    @Test fun alwaysAllowAppliesToPlaybackAndDownloadWithoutForwardingSecrets(): Unit = runBlocking {
        val previous = PlaybackHttpPolicy.state.value.mode
        try {
            PlaybackHttpPolicy.initialize(PlaybackHttpMode.AlwaysAllow.name) { true }
            MockWebServer().use { secure ->
                MockWebServer().use { clear ->
                    val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
                    secure.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
                    val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
                    val client = downloadHttpClient.newBuilder().proxy(Proxy.NO_PROXY)
                        .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
                    secure.enqueue(MockResponse().setResponseCode(302).setHeader("Location", clear.url("/v")))
                    clear.enqueue(videoResponse())
                    val item = downloadItem(secure.url("/once").toString()).copy(httpConsent = false)
                    val out = transferAndroidDownload(item, temporary.newFolder(), null, client,
                        onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                    assertContentEquals(testClip(), out.readBytes())
                    assertEquals(1, secure.requestCount)
                    assertEquals(1, clear.requestCount)
                    assertNull(clear.takeRequest().getHeader("Authorization"))
                }
            }
        } finally {
            PlaybackHttpPolicy.initialize(previous.name) { true }
        }
    }

    @Test fun conditional406FallsBackOnceAtTheFinalUrl(): Unit = runBlocking {
        MockWebServer().use { source ->
            MockWebServer().use { target ->
                source.enqueue(MockResponse().setResponseCode(302).setHeader("Location", target.url("/media")))
                target.enqueue(MockResponse().setResponseCode(406))
                target.enqueue(MockResponse().setBody(Buffer().write(media)).setHeader("ETag", tag))
                val item = downloadItem(source.url("/once").toString())
                val dir = temporary.newFolder()
                File(dir, "${item.fileName}.part").writeBytes(media.copyOf(cut))
                val out = transferAndroidDownload(item, dir, tag,
                    onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                assertContentEquals(media, out.readBytes())
                assertEquals(1, source.requestCount)
                assertEquals(2, target.requestCount)
                assertEquals("bytes=$cut-", target.takeRequest().getHeader("Range"))
                val retry = target.takeRequest()
                for (key in listOf("Range", "If-Range", "Authorization", "Cookie")) assertNull(retry.getHeader(key))
            }
        }
    }

    @Test fun http10ContinuationRequiresFreshSocketUnlessPersistent(): Unit = runBlocking {
        for (persistent in listOf(false, true)) {
            MockWebServer().use { server ->
                server.enqueue(range(0, cut - 1).setStatus("HTTP/1.0 206 Partial Content").apply {
                    if (persistent) setHeader("Connection", "keep-alive")
                })
                server.enqueue(range(cut, media.lastIndex))
                val item = downloadItem(server.url("/legacy").toString())
                val out = transferAndroidDownload(item, temporary.newFolder(), null,
                    onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                assertContentEquals(media, out.readBytes())
                assertEquals(2, server.requestCount)
                assertEquals(0, server.takeRequest().sequenceNumber)
                val request = server.takeRequest()
                assertEquals(if (persistent) 1 else 0, request.sequenceNumber)
                assertEquals("bytes=$cut-", request.getHeader("Range"))
                assertEquals(tag, request.getHeader("If-Range"))
            }
        }
    }

    @Test fun closeTokenPreventsReusingAClosingSocketWithoutExtraRequests(): Unit = runBlocking {
        for (options in listOf(listOf("X-Transport, ClOsE"), listOf("close", "X-Transport"), listOf("X-Transport"))) {
            MockWebServer().use { server ->
                server.enqueue(range(0, cut - 1).apply { options.forEach { addHeader("Connection", it) } })
                server.enqueue(range(cut, media.lastIndex))
                val item = downloadItem(server.url("/media").toString())
                val out = transferAndroidDownload(item, temporary.newFolder(), null,
                    onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                assertContentEquals(media, out.readBytes())
                assertEquals(2, server.requestCount)
                assertEquals(0, server.takeRequest().sequenceNumber)
                val next = server.takeRequest()
                assertEquals(if (options == listOf("X-Transport")) 1 else 0, next.sequenceNumber)
                assertEquals("bytes=$cut-", next.getHeader("Range"))
                assertEquals(tag, next.getHeader("If-Range"))
            }
        }
    }

    @Test fun ignoredRangeWithMatchingTagRetainsMeasuredTotalAndVerifiedBytes(): Unit = runBlocking {
        MockWebServer().use { server ->
            val item = downloadItem(server.url("/media").toString()).copy(totalBytes = media.size.toLong())
            val dir = temporary.newFolder()
            val saved = File(dir, "${item.fileName}.part")
            val prefix = media.copyOf(cut + 5)
            saved.writeBytes(prefix)
            // A parseable MP4 prefix with clean chunked EOF is still not the entire known file.
            server.enqueue(MockResponse().setHeader("ETag", tag).setChunkedBody(Buffer().write(testClip()), 8192))
            server.enqueue(range(prefix.size, media.lastIndex))
            val out = transferAndroidDownload(item, dir, tag, quickReconnect = true,
                onHeaders = { total, _ -> assertEquals(item.totalBytes, total) },
                onReconnect = { bytes, total ->
                    assertEquals(prefix.size.toLong(), bytes)
                    assertEquals(item.totalBytes, total)
                    assertContentEquals(prefix, saved.readBytes())
                }, onProgress = { _, _ -> })
            assertContentEquals(media, out.readBytes())
            assertEquals(2, server.requestCount)
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("bytes=${prefix.size}-", request.getHeader("Range"))
                assertEquals(tag, request.getHeader("If-Range"))
            }
        }
    }

    @Test fun ignoredRangeVerifiesOverlapBeforeAppendingEvenWithTheSameTag(): Unit = runBlocking {
        MockWebServer().use { server ->
            val item = downloadItem(server.url("/media").toString()).copy(totalBytes = media.size.toLong())
            val dir = temporary.newFolder()
            val prefix = media.copyOf(cut + 5)
            val partial = File(dir, "${item.fileName}.part").apply { writeBytes(prefix) }
            val changed = media.copyOf().apply { this[cut] = (this[cut] + 1).toByte() }
            server.enqueue(MockResponse().setHeader("ETag", tag).setBody(Buffer().write(changed)))
            server.enqueue(MockResponse().setHeader("ETag", tag).setChunkedBody(Buffer().write(media), 65536))
            assertFailsWith<InvalidDownloadRange> {
                transferAndroidDownload(item, dir, tag, quickReconnect = true,
                    onHeaders = { _, _ -> }, onProgress = { _, _ -> error("unverified prefix") })
            }
            assertEquals(1, server.requestCount)
            assertContentEquals(prefix, partial.readBytes())
            val out = transferAndroidDownload(item, dir, tag,
                onHeaders = { total, _ -> assertEquals(item.totalBytes, total) },
                onProgress = { bytes, _ -> assertTrue(bytes > prefix.size) })
            assertContentEquals(media, out.readBytes())
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun shortChunkedBodyBeyondVerifiedPrefixDoesNotBecomeComplete(): Unit = runBlocking {
        MockWebServer().use { server ->
            val item = downloadItem(server.url("/media").toString()).copy(totalBytes = media.size.toLong())
            val dir = temporary.newFolder()
            val partial = File(dir, "${item.fileName}.part").apply { writeBytes(media.copyOf(cut)) }
            server.enqueue(MockResponse().setHeader("ETag", tag)
                .setChunkedBody(Buffer().write(media, 0, 2 * cut), 65536))
            assertFailsWith<EOFException> {
                transferAndroidDownload(item, dir, tag,
                    onHeaders = { total, _ -> assertEquals(item.totalBytes, total) }, onProgress = { _, _ -> })
            }
            assertContentEquals(media.copyOf(2 * cut), partial.readBytes())
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun cancellingDuringOverlapKeepsRealPrefixForTheNextNetwork(): Unit = runBlocking {
        MockWebServer().use { server ->
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val item = downloadItem(server.url("/media").toString()).copy(
                downloadedBytes = cut.toLong(), totalBytes = media.size.toLong())
            val original = scheduler.store.begin(item)
            scheduler.store.update(item.fileName, original.generation) { it.copy(validator = tag) }
            scheduler.directory.mkdirs()
            val prefix = media.copyOf(cut)
            val partial = File(scheduler.directory, "${item.fileName}.part").apply { writeBytes(prefix) }
            server.enqueue(MockResponse().setHeader("ETag", tag).setBody(Buffer().write(media)))
            val run = launch {
                val job = coroutineContext.job
                scheduler.execute(original) { progress ->
                    if (progress.item.downloadedBytes in 1L until cut.toLong()) {
                        assertEquals(progress, scheduler.store.transfers.value[item.fileName])
                        assertEquals(cut.toLong(), scheduler.store.get(item.fileName)?.item?.downloadedBytes)
                        job.cancel()
                    }
                }
            }
            run.join()
            assertTrue(run.isCancelled)
            assertEquals(1, server.requestCount)
            assertContentEquals(prefix, partial.readBytes())
            val next = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val restored = assertNotNull(next.store.get(item.fileName))
            assertEquals(cut.toLong(), restored.item.downloadedBytes)
            assertEquals(item.totalBytes, restored.item.totalBytes)
            assertEquals(tag, restored.validator)
            server.enqueue(range(cut, media.lastIndex))
            assertFalse(next.execute(restored) {})
            assertEquals(2, server.requestCount)
            repeat(2) { assertEquals("bytes=$cut-", server.takeRequest().getHeader("Range")) }
            assertContentEquals(media, File(next.directory, item.fileName).readBytes())
        }
    }

    @Test fun connectionDiagnosticsDistinguishFailuresWithoutExposingTheLink() {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        val item = downloadItem()
        val privateLink = "https://private.example/video?token=secret"
        val errors = listOf(UnknownHostException(privateLink), ConnectException(privateLink),
            SSLHandshakeException(privateLink), SocketTimeoutException(privateLink), SocketException(privateLink),
            ProtocolException(privateLink), IOException(privateLink))
        val messages = errors.map { error ->
            scheduler.fail(scheduler.store.begin(item), error)
            val message = assertNotNull(scheduler.store.get(item.fileName)?.item?.errorMessage)
            assertFalse("private" in message || "secret" in message)
            message
        }
        assertEquals(errors.size, messages.distinct().size)
        assertTrue("DNS" in messages[0])
        assertTrue("TLS" in messages[2])
    }

    @Test fun boundedPartialResponsesCompleteInOrder(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(range(cut, 2 * cut - 1))
            server.enqueue(range(2 * cut, media.lastIndex))
            val item = downloadItem(server.url("/video").toString())
            val dir = temporary.newFolder()
            File(dir, "${item.fileName}.part").writeBytes(media.copyOf(cut))
            val out = transferAndroidDownload(item, dir, tag, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertContentEquals(media, out.readBytes())
            assertEquals(2, server.requestCount)
            repeat(2) {
                val req = server.takeRequest()
                assertEquals("bytes=${(it+1)*cut}-", req.getHeader("Range"))
                assertEquals(tag, req.getHeader("If-Range"))
            }
        }
    }

    @Test fun fullRequest406AndChallengesAreTerminal(): Unit = runBlocking {
        for (header in listOf(null, "Retry-After", "WWW-Authenticate", "Proxy-Authenticate")) {
            MockWebServer().use { server ->
                val item = downloadItem(server.url("/media").toString())
                val folder = temporary.newFolder()
                if (header != null) File(folder, "${item.fileName}.part").writeBytes(media.copyOf(cut))
                server.enqueue(MockResponse().setResponseCode(406).apply { if (header != null) setHeader(header, "10") })
                server.enqueue(videoResponse())
                val error = assertFailsWith<DownloadHttpException> {
                    transferAndroidDownload(item, folder, tag, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                }
                assertEquals(406, error.statusCode)
                assertFalse(shouldRetryAndroidDownload(error, 0))
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun failedFullResponseLeavesPrefixAvailable(): Unit = runBlocking {
        for (replacement in listOf(
            MockResponse().setResponseCode(406),
            MockResponse().setResponseCode(403),
            MockResponse().setBody("partial page"),
            MockResponse().setBody("aborted").setHeader("Content-Length", 100)
                .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_END),
        )) {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(406))
                server.enqueue(replacement)
                val item = downloadItem(server.url("/movie").toString())
                val dir = temporary.newFolder()
                val file = File(dir, "${item.fileName}.part")
                file.writeBytes(media.copyOf(cut))
                assertFailsWith<java.io.IOException> {
                    transferAndroidDownload(item, dir, tag, quickReconnect = true,
                        onHeaders = { _, _ -> error("old validator must survive") }, onProgress = { _, _ -> })
                }
                assertEquals(2, server.requestCount)
                assertContentEquals(media.copyOf(cut), file.readBytes())
                assertEquals(listOf(file), dir.listFiles()!!.toList())
            }
        }
    }

    @Test fun invalidSegmentCannotChangeSavedPrefix(): Unit = runBlocking {
        for (response in listOf(
            range(cut, cut + 15),
            range(cut, 2 * cut - 1).removeHeader("ETag"),
            range(cut, 2 * cut - 1).setHeader("ETag", "\"changed\""),
            range(cut, 2 * cut - 1).setHeader("Content-Length", cut - 1),
            range(cut, 2 * cut - 1).setHeader("Content-Encoding", "gzip"),
        )) {
            MockWebServer().use { server ->
                server.enqueue(response)
                val dir = temporary.newFolder()
                val item = downloadItem(server.url("/clip").toString())
                val prefix = File(dir, "${item.fileName}.part")
                prefix.writeBytes(media.copyOf(cut))
                assertFailsWith<InvalidOfflineVideo> {
                    transferAndroidDownload(item, dir, tag, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                }
                assertEquals(1, server.requestCount)
                assertContentEquals(media.copyOf(cut), prefix.readBytes())
            }
        }
    }

    @Test fun policyChangePausesForConsentWithoutContactingHttpOrGrantingFromQueue(): Unit = runBlocking {
        val previous = PlaybackHttpPolicy.state.value.mode
        try {
            PlaybackHttpPolicy.initialize(PlaybackHttpMode.Ask.name) { true }
            MockWebServer().use { server ->
                val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
                val item = downloadItem(server.url("/v").toString()).copy(httpConsent = false)
                server.enqueue(videoResponse())
                assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
                val paused = scheduler.restore(item)
                assertTrue(paused.pendingHttpDecision)
                assertFalse(paused.httpConsent)
                assertEquals(0, server.requestCount)
                PlaybackHttpPolicy.initialize(PlaybackHttpMode.Block.name) { true }
                assertFalse(scheduler.execute(scheduler.store.begin(paused.copy(httpConsent = true))) {})
                assertEquals(DownloadStatus.Failed, scheduler.restore(item).status)
                assertEquals(0, server.requestCount)
            }
        } finally {
            PlaybackHttpPolicy.initialize(previous.name) { true }
        }
    }

    @Test fun differentReplacementLengthCannotPoisonTheNextResume(): Unit = runBlocking {
        MockWebServer().use { server ->
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val item = downloadItem(server.url("/video").toString()).copy(
                totalBytes = media.size.toLong(), downloadedBytes = cut.toLong(),
            )
            val original = scheduler.store.begin(item)
            scheduler.directory.mkdirs()
            val prefix = File(scheduler.directory, "${item.fileName}.part")
            prefix.writeBytes(media.copyOf(cut))
            scheduler.store.update(item.fileName, original.generation) { it.copy(validator = tag) }
            server.enqueue(MockResponse().setResponseCode(406))
            server.enqueue(MockResponse().setHeader("ETag", "\"other\"")
                .setBody("a different and interrupted representation")
                .setHeader("Content-Length", media.size + 9).setSocketPolicy(
                    okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_END))
            var preview = false
            assertTrue(scheduler.execute(original) {
                if (it.item.totalBytes == media.size + 9L) {
                    preview = true
                    val disk = AndroidDownloadScheduler(RuntimeEnvironment.getApplication()).store.get(item.fileName)
                    assertEquals(item.totalBytes, disk?.item?.totalBytes)
                    assertEquals(tag, disk?.validator)
                }
            })
            assertTrue(preview)
            val saved = assertNotNull(scheduler.store.get(item.fileName))
            assertEquals(tag, saved.validator)
            assertEquals(item.totalBytes, saved.item.totalBytes)
            assertEquals(item.downloadedBytes, saved.item.downloadedBytes)
            assertContentEquals(media.copyOf(cut), prefix.readBytes())
            server.enqueue(range(cut, media.lastIndex))
            assertFalse(scheduler.execute(saved) {})
            assertEquals(3, server.requestCount)
            assertContentEquals(media, File(scheduler.directory, item.fileName).readBytes())
        }
    }

    @Test fun incompleteFullResponseWithSameTagDoesNotReplaceOriginal(): Unit = runBlocking {
        MockWebServer().use { server ->
            val item = downloadItem(server.url("/v").toString()).copy(totalBytes = media.size.toLong())
            val dir = temporary.newFolder()
            val partial = File(dir, "${item.fileName}.part")
            partial.writeBytes(media.copyOf(cut))
            server.enqueue(MockResponse().setResponseCode(406))
            server.enqueue(MockResponse().setHeader("ETag", tag).setChunkedBody(Buffer().write(testClip()), 512))
            assertFailsWith<DownloadHttpException> {
                transferAndroidDownload(item, dir, tag, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            assertContentEquals(media.copyOf(cut), partial.readBytes())
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun rejectChangedSecondSliceButRetainGoodPrefix(): Unit = runBlocking {
        MockWebServer().use { server ->
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val item = downloadItem(server.url("/media").toString())
            server.enqueue(range(0, cut - 1))
            server.enqueue(range(cut, media.lastIndex).setHeader("ETag", "\"other\""))
            assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
            val saved = assertNotNull(scheduler.store.get(item.fileName))
            assertEquals(DownloadStatus.Failed, saved.item.status)
            assertEquals(cut.toLong(), saved.item.downloadedBytes)
            assertEquals(tag, saved.validator)
            assertContentEquals(media.copyOf(cut), File(scheduler.directory, "${item.fileName}.part").readBytes())
            assertEquals(2, server.requestCount)
        }
    }

    @Test @Config(sdk = [36])
    fun recoverAfterEightPointEightMiBWithoutProbingOrReplayingResolver(): Unit = runBlocking {
        MockWebServer().use { source ->
            MockWebServer().use { target ->
                val bytes = testClip() + ByteArray(18_453_000) { (it % 251).toByte() }
                val item = downloadItem(source.url("/entry").toString())
                source.enqueue(MockResponse().setResponseCode(302).setHeader("Location", target.url("/media")))
                target.enqueue(MockResponse().setHeader("ETag", tag).setBody(Buffer().write(bytes))
                    .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
                target.enqueue(MockResponse().setResponseCode(406))
                target.enqueue(MockResponse().setHeader("ETag", tag).setBody(Buffer().write(bytes)))
                val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
                assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
                assertEquals(DownloadStatus.Completed, scheduler.store.get(item.fileName)?.item?.status)
                assertContentEquals(bytes, File(scheduler.directory, item.fileName).readBytes())
                assertEquals(1, source.requestCount)
                assertEquals(3, target.requestCount)
                repeat(3) { index ->
                    val request = target.takeRequest()
                    assertEquals("GET", request.method)
                    assertEquals(if (index == 1) "bytes=${bytes.size/2}-" else null, request.getHeader("Range"))
                    assertNull(request.getHeader("Authorization"))
                }
            }
        }
    }
}
