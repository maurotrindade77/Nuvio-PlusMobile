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

    @Test
    fun ignoredRangeRestartsInsteadOfAppending(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(videoResponse())
            val directory = temporary.newFolder()
            File(directory, "video.mkv.part").writeText("old prefix")
            val output = transferAndroidDownload(downloadItem(server.url("/video").toString()), directory,
                "\"previous\"", onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertContentEquals(testClip(), output.readBytes())
        }
    }

    @Test
    fun unsatisfiedRangeRetriesFromZero(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(416))
            server.enqueue(videoResponse())
            val directory = temporary.newFolder()
            File(directory, "video.mkv.part").writeText("old prefix")
            val output = transferAndroidDownload(downloadItem(server.url("/video").toString()), directory,
                "\"previous\"", onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertContentEquals(testClip(), output.readBytes())
            assertEquals("bytes=10-", server.takeRequest().getHeader("Range"))
            assertNull(server.takeRequest().getHeader("Range"))
        }
    }

    private fun missingHeaders() = MockResponse()
        .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)

    @Test fun segmentHeaderLossRetriesOnlyTheFinalUrlAtTheVerifiedOffset(): Unit = runBlocking {
        MockWebServer().use { resolver ->
            MockWebServer().use { cdn ->
                resolver.enqueue(MockResponse().setResponseCode(302).setHeader("Location", cdn.url("/video")))
                cdn.enqueue(range(0, cut - 1))
                cdn.enqueue(missingHeaders())
                cdn.enqueue(range(cut, media.lastIndex))
                val item = downloadItem(resolver.url("/resolve").toString())
                val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
                assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
                val result = assertNotNull(scheduler.store.get(item.fileName))
                assertEquals(DownloadStatus.Completed, result.item.status)
                assertEquals(0, result.retryCount)
                assertContentEquals(media, File(scheduler.directory, item.fileName).readBytes())
                assertEquals(1, resolver.requestCount)
                assertEquals(3, cdn.requestCount)
                repeat(3) { index ->
                    val request = cdn.takeRequest()
                    assertEquals("/video", request.path)
                    assertNull(request.getHeader("Authorization"))
                    assertEquals(if (index == 0) null else "bytes=$cut-", request.getHeader("Range"))
                    assertEquals(if (index == 0) null else tag, request.getHeader("If-Range"))
                }
            }
        }
    }

    @Test fun segmentHeaderLossSharesTheSingleReconnectWithBodyLoss(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(range(0, cut - 1))
            server.enqueue(missingHeaders())
            server.enqueue(range(cut, media.lastIndex)
                .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            server.enqueue(MockResponse().setResponseCode(403))
            val dir = temporary.newFolder()
            val item = downloadItem(server.url("/video").toString())
            var retries = 0
            assertFailsWith<IOException> {
                transferAndroidDownload(item, dir, null, quickReconnect = true,
                    onReconnect = { bytes, total ->
                        retries++
                        assertEquals(cut.toLong(), bytes)
                        assertEquals(media.size.toLong(), total)
                    }, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            assertEquals(1, retries)
            assertEquals(3, server.requestCount)
            val partial = File(dir, "${item.fileName}.part").readBytes()
            assertTrue(partial.size in cut + 1 until media.size)
            assertContentEquals(media.copyOf(partial.size), partial)
        }
    }

    @Test fun segmentHeaderLossDuringReplacementPreservesOriginalOnDenial(): Unit = runBlocking {
        MockWebServer().use { server ->
            val dir = temporary.newFolder()
            val item = downloadItem(server.url("/video").toString()).copy(totalBytes = null)
            val old = ByteArray(cut) { 3 }
            val part = File(dir, "${item.fileName}.part").apply { writeBytes(old) }
            server.enqueue(MockResponse().setResponseCode(416))
            server.enqueue(range(0, cut * 2 - 1))
            server.enqueue(missingHeaders())
            server.enqueue(MockResponse().setResponseCode(403))
            var retries = 0
            val failure = assertFailsWith<DownloadHttpException> {
                transferAndroidDownload(item, dir, "\"old\"", quickReconnect = true,
                    onReconnect = { bytes, total ->
                        retries++
                        assertEquals(cut.toLong(), bytes)
                        assertNull(total)
                    }, onHeaders = { _, _ -> fail("Published temporary headers") },
                    onProgress = { _, _ -> fail("Published temporary progress") })
            }
            assertEquals(403, failure.statusCode)
            assertEquals(1, retries)
            assertEquals(4, server.requestCount)
            repeat(2) { server.takeRequest() }
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("bytes=${cut * 2}-", request.getHeader("Range"))
                assertEquals(tag, request.getHeader("If-Range"))
            }
            assertContentEquals(old, part.readBytes())
            assertFalse(File(dir, "${item.fileName}.part.new").exists())
        }
    }

    @Test fun segmentHeaderLossRejectsChangedVersion(): Unit = runBlocking {
        MockWebServer().use { server ->
            val dir = temporary.newFolder()
            val item = downloadItem(server.url("/video").toString())
            server.enqueue(range(0, cut - 1))
            server.enqueue(missingHeaders())
            server.enqueue(range(cut, media.lastIndex).setHeader("ETag", "\"changed\""))
            assertFailsWith<InvalidDownloadRange> {
                transferAndroidDownload(item, dir, null, quickReconnect = true,
                    onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            assertEquals(3, server.requestCount)
            assertContentEquals(media.copyOf(cut), File(dir, "${item.fileName}.part").readBytes())
        }
    }

    @Test fun segmentHeaderLossCannotRepeatAnInitialRequestOrDisabledRetry(): Unit = runBlocking {
        for (first in listOf(true, false)) {
            MockWebServer().use { server ->
                val dir = temporary.newFolder()
                val item = downloadItem(server.url("/video").toString())
                if (first) File(dir, "${item.fileName}.part").writeBytes(media.copyOf(cut))
                else server.enqueue(range(0, cut - 1))
                server.enqueue(missingHeaders())
                server.enqueue(range(cut, media.lastIndex))
                assertFailsWith<IOException> {
                    transferAndroidDownload(item, dir, tag.takeIf { first }, quickReconnect = first,
                        onReconnect = { _, _ -> fail("Unexpected retry") },
                        onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                }
                assertEquals(if (first) 1 else 2, server.requestCount)
            }
        }
    }

    @Test fun segmentedRestartDenialPreservesOriginalAfterRecreation(): Unit = runBlocking {
        MockWebServer().use { server ->
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val item = downloadItem(server.url("/media").toString()).copy(
                totalBytes = media.size.toLong(), downloadedBytes = cut.toLong())
            val original = scheduler.store.begin(item)
            scheduler.store.update(item.fileName, original.generation) { it.copy(validator = tag) }
            scheduler.directory.mkdirs()
            val prefix = media.copyOf(cut)
            val part = File(scheduler.directory, "${item.fileName}.part").apply { writeBytes(prefix) }
            server.enqueue(MockResponse().setResponseCode(416))
            server.enqueue(range(0, 2 * cut - 1).setHeader("ETag", "\"other\""))
            server.enqueue(MockResponse().setResponseCode(403))
            assertFalse(scheduler.execute(original) {})
            assertEquals(3, server.requestCount)
            val next = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val saved = assertNotNull(next.store.get(item.fileName))
            assertEquals(DownloadStatus.Failed, saved.item.status)
            assertEquals(tag, saved.validator)
            assertEquals(item.downloadedBytes, saved.item.downloadedBytes)
            assertContentEquals(prefix, part.readBytes())
            assertFalse(File(next.directory, "${item.fileName}.part.new").exists())
            server.enqueue(range(cut, media.lastIndex))
            assertFalse(next.execute(next.store.begin(saved.item)) {})
            assertEquals(4, server.requestCount)
            assertEquals("bytes=$cut-", server.takeRequest().getHeader("Range"))
            assertNull(server.takeRequest().getHeader("Range"))
            assertEquals("\"other\"", server.takeRequest().getHeader("If-Range"))
            val resumed = server.takeRequest()
            assertEquals(tag, resumed.getHeader("If-Range"))
            assertEquals("bytes=$cut-", resumed.getHeader("Range"))
            assertContentEquals(media, File(next.directory, item.fileName).readBytes())
        }
    }

    @Test fun segmentedRestartCommitsOnlyAfterAllSlicesAreValidated(): Unit = runBlocking {
        MockWebServer().use { server ->
            val dir = temporary.newFolder()
            val item = downloadItem(server.url("/media").toString()).copy(totalBytes = media.size.toLong() + 3)
            val prefix = ByteArray(cut)
            val part = File(dir, "${item.fileName}.part").apply { writeBytes(prefix) }
            server.enqueue(range(cut, media.lastIndex).removeHeader("ETag"))
            server.enqueue(range(0, 2 * cut - 1))
            server.enqueue(range(2 * cut, media.lastIndex))
            val changes = mutableListOf<Pair<Long?, String?>>()
            var preview = 0L
            val out = transferAndroidDownload(item, dir, "\"previous\"",
                onHeaders = { total, validator -> changes.add(total to validator) },
                onPreviewProgress = { bytes, _ ->
                    assertTrue(changes.isEmpty())
                    assertTrue(bytes > preview)
                    preview = bytes
                    if (bytes == media.size.toLong()) assertContentEquals(prefix, part.readBytes())
                }, onProgress = { _, _ -> fail("A provisional slice became durable") })
            assertEquals(media.size.toLong(), preview)
            assertEquals(listOf<Pair<Long?, String?>>(item.totalBytes to null, media.size.toLong() to tag), changes)
            assertEquals(3, server.requestCount)
            assertContentEquals(media, out.readBytes())
            assertFalse(File(dir, "${item.fileName}.part.new").exists())
        }
    }

    @Test fun segmentedRestartCannotLoopOnAnUnverifiedFinalSlice(): Unit = runBlocking {
        MockWebServer().use { server ->
            val dir = temporary.newFolder()
            val item = downloadItem(server.url("/media").toString())
            val prefix = media.copyOf(cut)
            val part = File(dir, "${item.fileName}.part").apply { writeBytes(prefix) }
            server.enqueue(MockResponse().setResponseCode(416))
            server.enqueue(range(0, 2 * cut - 1))
            server.enqueue(range(2 * cut, media.lastIndex).removeHeader("ETag"))
            server.enqueue(MockResponse().setResponseCode(403))
            assertFailsWith<InvalidDownloadRange> {
                transferAndroidDownload(item, dir, tag, quickReconnect = true,
                    onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            assertEquals(3, server.requestCount)
            assertContentEquals(prefix, part.readBytes())
            assertFalse(File(dir, "${item.fileName}.part.new").exists())
        }
    }

    @Test fun segmentedRestartInterruptionDoesNotReuseDiscardedSlices(): Unit = runBlocking {
        MockWebServer().use { server ->
            val dir = temporary.newFolder()
            val item = downloadItem(server.url("/media").toString()).copy(totalBytes = media.size.toLong() + 3)
            val prefix = ByteArray(cut)
            val part = File(dir, "${item.fileName}.part").apply { writeBytes(prefix) }
            server.enqueue(MockResponse().setResponseCode(416))
            server.enqueue(range(0, 2 * cut - 1))
            server.enqueue(range(2 * cut, media.lastIndex)
                .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            server.enqueue(videoResponse())
            var retries = 0
            val out = transferAndroidDownload(item, dir, "\"previous\"", quickReconnect = true,
                onReconnect = { bytes, total ->
                    retries++
                    assertEquals(cut.toLong(), bytes)
                    assertEquals(item.totalBytes, total)
                    assertContentEquals(prefix, part.readBytes())
                }, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertEquals(1, retries)
            assertEquals(4, server.requestCount)
            repeat(3) { server.takeRequest() }
            val request = server.takeRequest()
            assertNull(request.getHeader("If-Range"))
            assertNull(request.getHeader("Range"))
            assertContentEquals(testClip(), out.readBytes())
            assertFalse(File(dir, "${item.fileName}.part.new").exists())
        }
    }

    @Test fun ignoredRangeInterruptedReplacementRetriesOriginalPrefix(): Unit = runBlocking {
        MockWebServer().use { server ->
            val item = downloadItem(server.url("/media").toString()).copy(totalBytes = media.size.toLong())
            val dir = temporary.newFolder()
            val prefix = media.copyOf(cut)
            val saved = File(dir, "${item.fileName}.part").apply { writeBytes(prefix) }
            server.enqueue(MockResponse().setHeader("ETag", "\"other\"").setBody("different bytes")
                .setHeader("Content-Length", media.size + 17)
                .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_END))
            server.enqueue(range(cut, media.lastIndex))
            var reconnected = false
            val out = transferAndroidDownload(item, dir, tag, quickReconnect = true,
                onHeaders = { total, validator ->
                    assertEquals(item.totalBytes, total)
                    assertEquals(tag, validator)
                },
                onReconnect = { bytes, total ->
                    reconnected = true
                    assertEquals(cut.toLong(), bytes)
                    assertEquals(item.totalBytes, total)
                    assertContentEquals(prefix, saved.readBytes())
                }, onProgress = { _, _ -> })
            assertTrue(reconnected)
            assertFalse(File(dir, "${item.fileName}.part.new").exists())
            assertContentEquals(media, out.readBytes())
            assertEquals(2, server.requestCount)
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("bytes=$cut-", request.getHeader("Range"))
                assertEquals(tag, request.getHeader("If-Range"))
            }
        }
    }

    @Test fun ignoredRangeInvalidReplacementPreservesOldValidator(): Unit = runBlocking {
        MockWebServer().use { server ->
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val item = downloadItem(server.url("/media").toString()).copy(
                downloadedBytes = cut.toLong(), totalBytes = media.size.toLong())
            val original = scheduler.store.begin(item)
            scheduler.store.update(item.fileName, original.generation) { it.copy(validator = tag) }
            scheduler.directory.mkdirs()
            val prefix = media.copyOf(cut)
            val saved = File(scheduler.directory, "${item.fileName}.part").apply { writeBytes(prefix) }
            server.enqueue(MockResponse().setBody("not a video"))
            assertFalse(scheduler.execute(original) {})
            val next = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val restored = assertNotNull(next.store.get(item.fileName))
            assertEquals(DownloadStatus.Failed, restored.item.status)
            assertEquals(tag, restored.validator)
            assertEquals(item.totalBytes, restored.item.totalBytes)
            assertEquals(item.downloadedBytes, restored.item.downloadedBytes)
            assertContentEquals(prefix, saved.readBytes())
            assertFalse(File(next.directory, "${item.fileName}.part.new").exists())
            assertFalse(File(next.directory, item.fileName).exists())
            server.enqueue(range(cut, media.lastIndex))
            assertFalse(next.execute(next.store.begin(restored.item)) {})
            assertEquals(2, server.requestCount)
            repeat(2) { assertEquals("bytes=$cut-", server.takeRequest().getHeader("Range")) }
            assertContentEquals(media, File(next.directory, item.fileName).readBytes())
        }
    }

    @Test fun ignoredRangeValidReplacementSwapsOnlyAfterValidation(): Unit = runBlocking {
        MockWebServer().use { server ->
            val item = downloadItem(server.url("/media").toString())
            val dir = temporary.newFolder()
            val prefix = media.copyOf(cut)
            val saved = File(dir, "${item.fileName}.part").apply { writeBytes(prefix) }
            val clip = testClip()
            server.enqueue(videoResponse().setHeader("ETag", "\"new\""))
            var preview = false
            val changes = mutableListOf<Pair<Long?, String?>>()
            val out = transferAndroidDownload(item, dir, tag,
                onHeaders = { total, validator -> changes.add(total to validator) },
                onPreviewProgress = { _, _ ->
                    preview = true
                    assertTrue(changes.isEmpty())
                    assertContentEquals(prefix, saved.readBytes())
                }, onProgress = { _, _ -> fail("Replacement progress must not be persisted") })
            assertTrue(preview)
            assertEquals(listOf<Pair<Long?, String?>>(null to null, clip.size.toLong() to "\"new\""), changes)
            assertContentEquals(clip, out.readBytes())
            assertFalse(File(dir, "${item.fileName}.part.new").exists())
            assertEquals(1, server.requestCount)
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

    private fun endOfFile() = MockResponse().setResponseCode(416)
        .setHeader("Content-Range", "Bytes */${media.size}").setHeader("ETag", tag)

    @Test fun confirmedEofFinalizesAnAlreadySavedVideoWithoutAnotherGet(): Unit = runBlocking {
        MockWebServer().use { server ->
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val item = downloadItem(server.url("/movie").toString()).copy(totalBytes = media.size.toLong())
            val transfer = scheduler.store.begin(item)
            scheduler.store.update(item.fileName, transfer.generation) { it.copy(validator = tag) }
            scheduler.directory.mkdirs()
            val saved = File(scheduler.directory, "${item.fileName}.part").apply { writeBytes(media) }
            server.enqueue(endOfFile())
            server.enqueue(MockResponse().setResponseCode(403))
            assertFalse(scheduler.execute(transfer) {})
            val completed = assertNotNull(scheduler.store.get(item.fileName))
            assertEquals(DownloadStatus.Completed, completed.item.status)
            assertEquals(media.size.toLong(), completed.item.downloadedBytes)
            assertNull(completed.validator)
            assertTrue(completed.item.sourceHeaders.isEmpty())
            assertFalse(saved.exists())
            assertContentEquals(media, File(scheduler.directory, item.fileName).readBytes())
            assertEquals(1, server.requestCount)
            val request = server.takeRequest()
            assertEquals("bytes=${media.size}-", request.getHeader("Range"))
            assertEquals(tag, request.getHeader("If-Range"))
        }
    }

    @Test fun ambiguousEofOrInvalidLocalVideoCannotSkipTheFullRequest(): Unit = runBlocking {
        val size = media.size.toLong()
        val cases = listOf(
            endOfFile().removeHeader("ETag") to size,
            endOfFile().setHeader("ETag", "W/$tag") to size,
            endOfFile().setHeader("ETag", "\"changed\"") to size,
            endOfFile().addHeader("ETag", tag) to size,
            endOfFile().removeHeader("Content-Range") to size,
            endOfFile().setHeader("Content-Range", "bytes */${size + 1}") to size,
            endOfFile().addHeader("Content-Range", "bytes */$size") to size,
            endOfFile().setHeader("Content-Range", "bytes */18446744073709551615") to size,
            endOfFile() to null,
            endOfFile() to size + 1L,
            endOfFile() to size, // Invalid local bytes, despite a matching length.
        )
        MockWebServer().use { server ->
            cases.forEachIndexed { i, (reply, knownTotal) ->
                val dir = temporary.newFolder()
                val item = downloadItem(server.url("/video").toString()).copy(totalBytes = knownTotal)
                val bytes = if (i == cases.lastIndex) ByteArray(media.size) else media
                val saved = File(dir, "${item.fileName}.part").apply { writeBytes(bytes) }
                server.enqueue(reply)
                server.enqueue(MockResponse().setResponseCode(403))
                val failure = assertFailsWith<DownloadHttpException> {
                    transferAndroidDownload(item, dir, tag, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
                }
                assertEquals(403, failure.statusCode)
                assertContentEquals(bytes, saved.readBytes())
                assertEquals(2 * (i + 1), server.requestCount)
                assertEquals("bytes=$size-", server.takeRequest().getHeader("Range"))
                assertNull(server.takeRequest().getHeader("Range"))
            }
        }
    }

    @Test fun overlongChunkedSliceRollsBackOnlyTheNewBytesAndCanResume(): Unit = runBlocking {
        MockWebServer().use { server ->
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val item = downloadItem(server.url("/media").toString())
            server.enqueue(range(0, cut - 1))
            // Overshoot after more than one buffer has already been written to disk.
            server.enqueue(range(cut, media.lastIndex).setChunkedBody(
                Buffer().write(media, cut, media.size - cut).writeByte(1), 8192,
            ))
            assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
            val failed = assertNotNull(scheduler.store.get(item.fileName))
            assertEquals(DownloadStatus.Failed, failed.item.status)
            assertEquals(cut.toLong(), failed.item.downloadedBytes)
            assertEquals(tag, failed.validator)
            assertContentEquals(media.copyOf(cut), File(scheduler.directory, "${item.fileName}.part").readBytes())
            assertFalse(File(scheduler.directory, item.fileName).exists())
            assertEquals(2, server.requestCount)

            server.enqueue(range(cut, media.lastIndex))
            assertFalse(scheduler.execute(scheduler.store.begin(failed.item)) {})
            assertEquals(DownloadStatus.Completed, scheduler.store.get(item.fileName)?.item?.status)
            assertEquals(3, server.requestCount)
            assertNull(server.takeRequest().getHeader("Range"))
            repeat(2) {
                val next = server.takeRequest()
                assertEquals("bytes=$cut-", next.getHeader("Range"))
                assertEquals(tag, next.getHeader("If-Range"))
            }
            assertContentEquals(media, File(scheduler.directory, item.fileName).readBytes())
        }
    }

    @Test fun wildcardTotalResumesAfterAnInterruptionWithTheSameStrongTag(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("ETag", tag)
                .setBody(Buffer().write(media, 0, cut)).setHeader("Content-Length", media.size)
                .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_END))
            server.enqueue(range(cut, 2 * cut - 1)
                .setHeader("Content-Range", "Bytes $cut-${2 * cut - 1}/*"))
            server.enqueue(range(2 * cut, media.lastIndex)
                .setHeader("Content-Range", "bytes ${2 * cut}-${media.lastIndex}/*"))
            val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
            val item = downloadItem(server.url("/video").toString())
            assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
            assertEquals(DownloadStatus.Completed, scheduler.store.get(item.fileName)?.item?.status)
            assertContentEquals(media, File(scheduler.directory, item.fileName).readBytes())
            assertEquals(3, server.requestCount)
            assertNull(server.takeRequest().getHeader("Range"))
            for (from in listOf(cut, 2 * cut)) {
                val request = server.takeRequest()
                assertEquals("bytes=$from-", request.getHeader("Range"))
                assertEquals(tag, request.getHeader("If-Range"))
            }
        }
    }

    @Test fun neverInfersMissingTotalFromSliceLengthOrInvalidNumbers(): Unit = runBlocking {
        fun slice(total: String = "*") = range(cut, media.lastIndex)
            .setHeader("Content-Range", "bytes $cut-${media.lastIndex}/$total")
        val size = media.size.toLong()
        val cases = listOf(
            slice() to null,
            slice() to size - 1L,
            slice().removeHeader("ETag") to size,
            slice().setHeader("ETag", "\"other\"") to size,
            slice().setHeader("ETag", "W/$tag") to size,
            slice("18446744073709551615") to size,
            slice().addHeader("Content-Range", "bytes $cut-${media.lastIndex}/$size") to size,
        )
        MockWebServer().use { server ->
            cases.forEachIndexed { index, (reply, total) ->
                server.enqueue(reply)
                val dir = temporary.newFolder()
                val item = downloadItem(server.url("/v").toString()).copy(totalBytes = total)
                val prefix = File(dir, "${item.fileName}.part").apply { writeBytes(media.copyOf(cut)) }
                val error = assertFailsWith<InvalidDownloadRange> {
                    transferAndroidDownload(item, dir, tag, quickReconnect = true,
                        onHeaders = { _, _ -> error("Unexpected header change") }, onProgress = { _, _ -> })
                }
                assertFalse(shouldRetryAndroidDownload(error, 0))
                assertContentEquals(media.copyOf(cut), prefix.readBytes())
                assertEquals(index + 1, server.requestCount)
            }
        }
    }

    @Test fun binaryVideoMislabeledAsPlainTextStillRequiresMediaValidation(): Unit = runBlocking {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        MockWebServer().use { server ->
            val bodies = listOf(testClip(), testClip("mkv"), testClip().copyOf(12),
                "<html>private</html>".encodeToByteArray(), "#EXTM3U\n#EXTINF:2".encodeToByteArray())
            bodies.forEachIndexed { i, bytes ->
                server.enqueue(MockResponse().setHeader("Content-Type", "Text/Plain; charset=utf-8")
                    .setChunkedBody(Buffer().write(bytes), 5))
                val item = downloadItem(server.url("/file?token=secret").toString()).copy(fileName = "mislabel$i.mp4")
                assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
                val result = assertNotNull(scheduler.store.get(item.fileName)).item
                val destination = File(scheduler.directory, item.fileName)
                if (i < 2) {
                    assertEquals(DownloadStatus.Completed, result.status)
                    assertContentEquals(bytes, destination.readBytes())
                } else {
                    assertEquals(DownloadStatus.Failed, result.status)
                    assertFalse(destination.exists())
                    assertNull(result.localFileUri)
                }
                assertEquals(i + 1, server.requestCount)
                assertEquals("GET", server.takeRequest().method)
            }
        }
    }

    @Test fun directDownloadReportsSpecificReasonsWithoutResponseDataOrExtraGets(): Unit = runBlocking {
        val scheduler = AndroidDownloadScheduler(RuntimeEnvironment.getApplication())
        MockWebServer().use { server ->
            val responses = listOf(
                MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody("#EXTM3U"),
                MockResponse().setHeader("Content-Type", "text/html").setBody("<html>private</html>"),
                MockResponse().setResponseCode(204),
                videoResponse().setHeader("Content-Encoding", "gzip"),
                videoResponse().setResponseCode(206).setHeader("Content-Range", "bytes 123-456/789"),
            )
            val messages = responses.mapIndexed { i, response ->
                server.enqueue(response)
                val item = downloadItem(server.url("/file?token=secret").toString()).copy(fileName = "bad$i.mp4")
                assertFalse(scheduler.execute(scheduler.store.begin(item)) {})
                val result = assertNotNull(scheduler.store.get(item.fileName)).item
                assertEquals(DownloadStatus.Failed, result.status)
                assertFalse(File(scheduler.directory, item.fileName).exists())
                assertEquals(i + 1, server.requestCount)
                assertNotNull(result.errorMessage).also { assertFalse("private" in it || "secret" in it) }
            }
            assertEquals(responses.size, messages.distinct().size)
        }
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
