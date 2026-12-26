package com.nuvio.app.features.player

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.*

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class ProgressiveRangeCheckTest {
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
