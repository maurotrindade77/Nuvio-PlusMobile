package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadQueueOverviewTest {
    private fun transfer(id: String, bytes: Long = 100L, total: Long? = 500L, season: Int = 1) =
        downloadItem(id = id).copy(
            parentMetaId = "show", title = "Série", seasonNumber = season, episodeNumber = 1,
            downloadedBytes = bytes, totalBytes = total, status = DownloadStatus.Downloading,
        )

    @Test
    fun parallelRequestsUseLastCompletionAndIgnoreInactiveSpeeds() {
        val fast = transfer("fast", total = 1100)
        val slow = transfer("slow")
        val paused = transfer("paused").copy(status = DownloadStatus.Paused)
        val failed = transfer("failed").copy(status = DownloadStatus.Failed)
        val saved = transfer("saved").copy(status = DownloadStatus.Completed)
        val all = listOf(fast, slow, paused, failed, saved)
        val speeds = all.associate { it.id to 500L } + ("slow" to 3L)
        assertEquals(QueueOverview(2, 1400, 0, 503, 134), all.queueOverview(speeds))
        assertEquals(QueueOverview(0, 0, 0, 0, null), all.drop(2).queueOverview(speeds))
    }

    @Test
    fun missingLengthAllowsMeasuredRateButNoCompletionTime() {
        val inputs = listOf(transfer("known"), transfer("other", total = null))
        val result = inputs.queueOverview(mapOf("known" to 30L, "other" to 40L))
        assertEquals(QueueOverview(2, 400, 1, 70L, null), result)
    }

    @Test
    fun waitingJobsInvalidateTheEtaAndDoNotContributeAnOldRate() {
        for (stage in DownloadStage.entries) {
            val waiting = transfer("waiting").copy(stage = stage)
            val active = transfer("active")
            val result = listOf(active, waiting).queueOverview(mapOf("waiting" to 800L, "active" to 10L))
            assertEquals(QueueOverview(2, 800, 0, 10L, null), result)
        }
        val one = listOf(transfer("active"))
        assertNull(one.queueOverview(emptyMap()).secondsRemaining)
        assertNull(one.queueOverview(mapOf("active" to 0L)).secondsRemaining)
    }

    @Test
    fun malformedSizesAndExtremeCountersCannotWrap() {
        assertNull(remainingSeconds(-1, 10))
        assertNull(remainingSeconds(2, 0))
        assertEquals(1L, remainingSeconds(1, 300))
        assertEquals(60L, remainingSeconds(6000, 100))
        assertEquals(Long.MAX_VALUE, remainingSeconds(Long.MAX_VALUE, 1))
        val all = listOf(transfer("a", total = Long.MAX_VALUE), transfer("b"), transfer("c", total = 1))
        val result = all.queueOverview(all.associate { it.id to Long.MAX_VALUE })
        assertEquals(Long.MAX_VALUE, result.bytesRemaining)
        assertEquals(Long.MAX_VALUE, result.bytesPerSecond)
        assertEquals(1, result.unknownSizes)
        assertNull(result.secondsRemaining)
    }

    @Test
    fun seasonAndTextSelectionRestrictBatchActionsToVisibleIds() {
        val selected = transfer("a", season = 2).copy(episodeTitle = "A Lição")
        val second = selected.copy(id = "b", episodeNumber = 2)
        val all = listOf(selected, second, transfer("s1"), transfer("s2", season = 2), transfer("special", season = 0))
        val filtered = all.forSavedSeason(2).searchDownloads("licao")
        assertEquals(listOf("a", "b"), filtered.queueActionIds(pause = true, allowHttp = false))
        assertTrue(filtered.queueActionIds(pause = false, allowHttp = true).isEmpty())
        assertEquals(listOf(all.last()), all.forSavedSeason(0))
        assertEquals(all, all.forSavedSeason(null))
        assertTrue(all.forSavedSeason(3).isEmpty())
    }

    @Test
    fun selectionNeverApprovesRedirectsOrRestartsFailedOrCompletedItems() {
        val paused = transfer("paused").copy(status = DownloadStatus.Paused)
        val consent = paused.copy(id = "redirect", stage = DownloadStage.HttpRedirect)
        val inputs = listOf(paused, consent, paused, transfer("failed").copy(status = DownloadStatus.Failed),
            transfer("done").copy(status = DownloadStatus.Completed), transfer("active"))
        assertEquals(listOf("paused"), inputs.queueActionIds(pause = false, allowHttp = false))
        assertEquals(listOf("paused", "redirect"), inputs.queueActionIds(pause = false, allowHttp = true))
        assertEquals(listOf("active"), inputs.queueActionIds(pause = true, allowHttp = true))
    }
}
