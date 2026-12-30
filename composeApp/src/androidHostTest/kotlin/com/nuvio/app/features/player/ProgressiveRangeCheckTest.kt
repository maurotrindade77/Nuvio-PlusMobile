package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.datasource.DataSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.*

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class ProgressiveRangeCheckTest {
    @Test fun media3AcceptsFull206WithoutProbingOrBreakingLaterSeeks() {
        MockWebServer().use { server ->
            val entry = server.url("/video.mp4")
            val factory = PlayerPlaybackNetworking.createHttpDataSourceFactory(
                sourceUrl = entry.toString(),
                progressive = ProgressiveRangeCheck(entry),
            )
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4")
                .setHeader("Content-Range", "bytes 0-5/6").setHeader("ETag", "\"a\"").setBody("abcdef"))
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4")
                .setHeader("Content-Range", "bytes 3-5/6").setHeader("ETag", "\"a\"").setBody("def"))
            val spec = DataSpec(Uri.parse(entry.toString()))
            for (offset in listOf(0L, 3L)) {
                val source = factory.createDataSource()
                try {
                    val length = source.open(spec.subrange(offset))
                    assertEquals(6L - offset, length)
                    val bytes = ByteArray(length.toInt())
                    var read = 0
                    while (read < bytes.size) {
                        val count = source.read(bytes, read, bytes.size - read)
                        assertTrue(count > 0)
                        read += count
                    }
                    assertEquals("abcdef".drop(offset.toInt()), bytes.decodeToString())
                } finally {
                    source.close()
                }
            }
            assertEquals(2, server.requestCount)
            assertNull(server.takeRequest().getHeader("Range"))
            assertEquals("bytes=3-", server.takeRequest().getHeader("Range"))
        }
    }

    @Test fun implicitFullResponseRequiresKnownCompleteLengthAndRetainsValidator() {
        val check = assertNotNull(ProgressiveRangeCheck.forSource("https://example.invalid/movie.mp4"))
        for (interval in listOf("bytes 1-4/5", "bytes 0-3/5", "bytes 0-3/*", "bytes 0-2/3")) {
            assertFalse(check.accepts(null, 206, interval, 4, "\"old\""))
        }
        assertFalse(check.accepts(null, 206, "bytes 0-3/4", -1, "\"old\""))
        assertTrue(check.accepts(null, 206, "bytes 0-3/4", 4, "\"same\""))
        assertFalse(check.accepts("bytes=1-", 206, "bytes 1-3/4", 3, "\"new\""))
        assertFalse(check.accepts(null, 206, "bytes 0-4/5", 5, "\"same\""))
    }

    @Test fun ambiguousOrEncodedUnsolicited206IsRejected() {
        MockWebServer().use { server ->
            val entry = server.url("/video.mp4")
            val client = OkHttpClient.Builder().addInterceptor(ProgressiveRangeCheck(entry)).build()
            val request = Request.Builder().url(entry).header("Accept-Encoding", "identity").build()
            val replies = listOf(
                MockResponse().setBody("data").setHeader("Content-Encoding", "gzip"),
                MockResponse().setBody("data").addHeader("Content-Range", "bytes 0-3/4"),
                MockResponse().setBody("data").addHeader("Content-Length", "4"),
                MockResponse().setChunkedBody("data", 1),
            )
            for (reply in replies) {
                server.enqueue(reply.setResponseCode(206).addHeader("Content-Range", "bytes 0-3/4"))
                val error = assertFailsWith<MediaIntervalFailure> { client.newCall(request).execute().close() }
                assertEquals(IntervalIssue.RANGE, error.reason)
            }
            assertEquals(replies.size, server.requestCount)
        }
    }

    @Test fun validatorIsPerItemAndOnlyStrongChangesCanTriggerOneRestart() {
        val check = assertNotNull(ProgressiveRangeCheck.forSource("https://example.invalid/file.mp4"))
        fun accepts(tag: String, bytes: String = "bytes 100-199/300") =
            check.accepts("bytes=100-199", 206, bytes, 100, tag)
        assertTrue(accepts("\"A\""))
        assertTrue(accepts("W/\"B\""))
        assertFalse(accepts("\"A\"", "bytes 0-99/300"))
        assertFalse(accepts("\"A\"", "bytes 100-199/301"))
        assertFalse(check.restartAfterChange(IntervalIssue.SIZE))
        assertFalse(check.restartAfterChange(IntervalIssue.RANGE))
        assertFalse(accepts("\"B\""))
        assertTrue(check.restartAfterChange(IntervalIssue.ETAG))
        assertTrue(accepts("\"B\""))
        assertFalse(accepts("\"C\""))
        assertFalse(check.restartAfterChange(IntervalIssue.ETAG))
        assertNull(ProgressiveRangeCheck.forSource("https://example.invalid/a.m3u8"))
        assertNull(ProgressiveRangeCheck.forSource("https://example.invalid/a.mpd"))
    }

    @Test fun noProbeAndNoMixedRepresentation() {
        MockWebServer().use { server ->
            server.start()
            val entry = server.url("/movie.mp4")
            val client = OkHttpClient.Builder().addInterceptor(ProgressiveRangeCheck(entry)).build()
            for (tag in listOf("A", "B")) {
                server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"$tag\"")
                    .setHeader("Content-Range", "bytes 0-1/12").setBody("xy"))
            }
            val request = Request.Builder().url(entry).header("Range", "bytes=0-1").build()
            client.newCall(request).execute().use { assertEquals("xy", it.body.string()) }
            val error = assertFailsWith<MediaIntervalFailure> { client.newCall(request).execute().close() }
            assertEquals(IntervalIssue.ETAG, error.reason)
            assertEquals(2, server.requestCount)
        }
    }
}
