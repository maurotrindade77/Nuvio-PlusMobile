@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import java.io.IOException
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveManifestSessionTest {
    private fun error(code: Int, path: String = "child") = InvalidResponseCodeException(
        code, null, null, emptyMap(), DataSpec(Uri.parse("https://example.test/$path")), ByteArray(0),
    )

    @Test
    fun canceledBeforeTerminalErrorAndNewExceptionInstanceRetainManifestEvidence() {
        val tracker = LiveLoadTracker()
        tracker.observe(true, true)
        assertFalse(tracker.established)
        tracker.rendered()
        tracker.observe(true, true)
        assertTrue(tracker.established)
        tracker.started(1)
        for (at in listOf(10658L, 11159L, 12688L, 15239L, 19857L, 24365L, 29853L)) {
            val http = error(404)
            tracker.failed(LoadEventInfo(1, http.dataSpec, at), MediaLoadData(C.DATA_TYPE_MANIFEST), IOException(http))
        }
        tracker.canceled(1)
        assertEquals(LiveResource.Manifest, tracker.match(error(404), 32951))
        assertNull(tracker.match(error(404, "different"), 32951))
        assertNull(tracker.match(error(410), 32951))
        tracker.beginAttempt()
        tracker.failed(LoadEventInfo(1, error(404).dataSpec, 33000), MediaLoadData(C.DATA_TYPE_MANIFEST), error(404))
        assertNull(tracker.match(error(404), 33001))
        assertFalse(tracker.established)
    }

    @Test
    fun successfulRetryClearsEvidenceAndOtherResourcesDoNotBecomeManifestFailures() {
        val tracker = LiveLoadTracker()
        tracker.rendered()
        tracker.observe(false, true)
        assertFalse(tracker.established)
        for ((type, track, kind) in listOf(
            Triple(C.DATA_TYPE_DRM, C.TRACK_TYPE_UNKNOWN, LiveResource.Key),
            Triple(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_AUDIO, LiveResource.Audio),
            Triple(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_VIDEO, LiveResource.Segment),
            Triple(C.DATA_TYPE_MANIFEST, C.TRACK_TYPE_TEXT, LiveResource.Subtitle),
            Triple(C.DATA_TYPE_MANIFEST, C.TRACK_TYPE_UNKNOWN, LiveResource.Manifest),
        )) {
            for (status in listOf(404, 410, 401, 403, 429, 503)) {
                val http = error(status)
                tracker.started(2)
                val data = MediaLoadData(type, track, null, 0, null, 0, 0)
                tracker.failed(LoadEventInfo(2, http.dataSpec, 10), data, http)
                assertEquals(kind.takeIf { status == 404 || status == 410 }, tracker.match(error(status), 20))
                tracker.completed(2)
                assertNull(tracker.match(http, 21))
            }
        }
    }

    @Test
    fun dynamicManifestRequiresRepeatedFailureAndEmptyBuffer() {
        val tracker = LiveLoadTracker()
        tracker.started(9)
        tracker.rendered()
        tracker.observe(true, true)
        val http = error(404)
        fun retry() = tracker.failed(LoadEventInfo(9, http.dataSpec, 2_000), MediaLoadData(C.DATA_TYPE_MANIFEST), http)
        repeat(3) { retry() }
        assertNull(tracker.stalledMpd(3000, 0))
        retry()
        assertNull(tracker.stalledMpd(3000, 3021))
        assertEquals(404, tracker.stalledMpd(3000, 0))
        tracker.completed(9)
        assertNull(tracker.stalledMpd(3000, 0))
    }

    @Test
    fun singleDeadlineIncludesRenewalAndPauseIsNotProgress() {
        var now = 500L
        val session = LiveManifestSession { now }
        assertEquals(LiveManifestSession.Step.Reload, session.next())
        now += 35_000
        assertEquals(LiveManifestSession.Step.Renew, session.next())
        assertEquals(5_000L, session.remainingMs)
        assertEquals(LiveManifestSession.Step.Stop, session.next())
        assertTrue(session.observe(0, false, true))
        repeat(30) { session.observe(it * 1000L, false, true) }
        assertEquals(LiveManifestSession.Step.Stop, session.next())
        repeat(17) { session.observe(it * 1000L, true, false) }
        assertEquals(LiveManifestSession.Step.Reload, session.next())
        now += 40_001
        assertEquals(LiveManifestSession.Step.Stop, session.next())
    }
}
