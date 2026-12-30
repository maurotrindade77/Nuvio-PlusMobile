package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpeedDisplayTest {
    private val item = downloadItem()
    private val tracker = DownloadSpeedTracker()

    private fun sample(at: Long, bytes: Long): Long? {
        tracker.update(listOf(item.copy(updatedAtEpochMs = at, downloadedBytes = bytes)))
        return tracker.speeds[item.id]
    }

    @Test fun stallExpiresWithoutNewProgressAndResetsTheEstimate() {
        assertNull(sample(1_000, 100))
        assertEquals(160_000L, sample(2_000, 160_100))
        assertEquals(5_000L, tracker.expireIdle(2_000))
        // Metadata changes and duplicate snapshots are not new payload bytes.
        assertEquals(160_000L, sample(6_000, 160_100))
        assertEquals(1L, tracker.expireIdle(6_999))
        assertNull(tracker.expireIdle(7_000))
        assertEquals(0L, tracker.speeds[item.id])
        assertEquals(0L, sample(9_000, 160_100))
        assertNull(sample(10_000, 160_200))
        assertEquals(2_300_000L, sample(11_000, 2_460_200))
    }

    @Test fun reconnectAfterBackgroundDoesNotAverageInIdleTime() {
        assertNull(sample(1_000, 50))
        assertEquals(1_000L, sample(2_000, 1_050))
        assertNull(sample(12_000, 3_050))
        assertEquals(200L, sample(13_000, 3_250))
        assertNull(sample(14_000, 15))
    }

    @Test fun onlyReceivingDownloadsScheduleIdleChecks() {
        sample(1_000, 50)
        assertNull(tracker.expireIdle(6_000))
        assertEquals(0L, tracker.speeds[item.id])
        for (inactive in listOf(
            item.copy(status = DownloadStatus.Paused),
            item.copy(status = DownloadStatus.Failed),
            item.copy(stage = DownloadStage.Connecting),
            item.copy(stage = DownloadStage.Retry),
            item.copy(totalBytes = 50),
        )) {
            tracker.update(listOf(inactive.copy(downloadedBytes = 50, updatedAtEpochMs = 6_100)))
            assertNull(tracker.expireIdle(6_200))
            assertTrue(tracker.speeds.isEmpty())
        }
    }

    @Test fun onlySafeShortProviderNamesAppearInRows() {
        for (name in listOf("Verya", "BestCine", "Fênix Plus", "Fênix+")) {
            assertEquals(name, item.copy(providerName = name).activeSubtitle(false))
            assertEquals(name, item.copy(providerName = name).activeSubtitle(true))
        }
        for (name in listOf(
            "https://invalid/path", "example.org", "host?key=private", "x@y", "Name\nkey", "a".repeat(33),
            "Name\u202Etext", "  ",
        )) {
            assertNull(item.copy(providerName = name).activeSubtitle(false))
        }
    }

    @Test fun httpConsentIsNeutralOnlyForAPausedDecision() {
        val pending = item.copy(status = DownloadStatus.Paused, stage = DownloadStage.HttpRedirect)
        assertTrue(pending.pendingHttpDecision)
        assertNotNull(pending.waitLabel())
        val blocked = pending.copy(status = DownloadStatus.Failed)
        assertFalse(blocked.pendingHttpDecision)
        assertNull(blocked.waitLabel())
        assertFalse(pending.copy(stage = null).pendingHttpDecision)
    }
}
