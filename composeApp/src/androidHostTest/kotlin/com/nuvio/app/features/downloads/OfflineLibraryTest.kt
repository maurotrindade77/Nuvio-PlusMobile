package com.nuvio.app.features.downloads

import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfflineLibraryTest {
    private fun episode(season: Int, number: Int) = downloadItem(id = "s${season}e$number").copy(
        parentMetaId = "show",
        contentType = "series",
        parentMetaType = "series",
        seasonNumber = season,
        episodeNumber = number,
        videoId = "show:$season:$number",
        status = DownloadStatus.Completed,
        localFileUri = "file:///series/$season-$number.mkv",
    )

    @Test
    fun usesOnlyMatchingShowAndEpisodeEvenWithReusedVideoIdAndUnknownDuration() {
        val item = episode(2, 1)
        val match = WatchProgressEntry(
            contentType = "series", parentMetaId = item.parentMetaId, parentMetaType = "series",
            videoId = item.videoId, title = item.title, seasonNumber = 2, episodeNumber = 1,
            lastPositionMs = 45_000, durationMs = 0, lastUpdatedEpochMs = 20,
        )
        val index = DownloadProgressIndex(listOf(
            match.copy(lastUpdatedEpochMs = 10), match, match.copy(parentMetaId = "other", lastUpdatedEpochMs = 30),
            match.copy(seasonNumber = 1, lastUpdatedEpochMs = 40), match.copy(episodeNumber = 2, lastUpdatedEpochMs = 50),
        ))
        assertEquals(match, index.find(item))
        assertNull(index.find(item.copy(episodeNumber = 3)))
        val status = item.watchStatus(index)
        assertTrue(status.canResume)
        assertEquals(20L, status.lastUpdatedEpochMs)
        assertEquals(0L, status.remainingMs)
    }

    @Test
    fun mostRecentlyPlayedPartialWinsOverEpisodeOrder() {
        val older = episode(1, 5)
        val newer = episode(2, 1)
        val first = episode(1, 1)
        val statuses = mapOf(
            older.id to DownloadWatchStatus(progress = 0.7f, lastUpdatedEpochMs = 100),
            newer.id to DownloadWatchStatus(progress = 0.2f, lastUpdatedEpochMs = 200),
            first.id to DownloadWatchStatus(),
        )
        val saved = listOf(older, first, newer)
        assertEquals(newer, saved.offlineSuggestion(statuses))
        assertEquals(older, saved.offlineSuggestion(statuses, unavailableIds = setOf(newer.id)))
        assertEquals(newer, saved.offlineSuggestion(statuses))
    }

    @Test
    fun playsRemainingRegularEpisodesBeforeSpecialsAndStopsWhenWatched() {
        val first = episode(1, 1)
        val next = episode(1, 2)
        val special = episode(0, 1)
        val all = listOf(special, episode(2, 1), next, first)
        val watched = DownloadWatchStatus(isWatched = true)
        val statuses = all.associate { it.id to DownloadWatchStatus() } + (first.id to watched)
        assertEquals(next, all.offlineSuggestion(statuses))
        assertEquals(special, listOf(special, first).offlineSuggestion(statuses))
        assertNull(all.offlineSuggestion(all.associate { it.id to watched }))
    }

    @Test
    fun excludesFailedPausedIncompleteAndMissingFiles() {
        val items = listOf(
            episode(2, 1).copy(status = DownloadStatus.Failed),
            episode(2, 2).copy(status = DownloadStatus.Paused),
            episode(2, 3).copy(status = DownloadStatus.Downloading),
            episode(2, 4).copy(localFileUri = null),
            episode(2, 5).copy(localFileUri = ""),
        )
        assertNull(items.offlineSuggestion(items.associate { it.id to DownloadWatchStatus(progress = 0.5f) }))
        assertEquals(mapOf("show" to 1), items.downloadingByShow())
        assertTrue(items.take(2).downloadingByShow().isEmpty())
    }

    @Test
    fun offersSourceSelectionOnlyForIdentifiedPendingItems() {
        val saved = episode(2, 1)
        val failed = saved.copy(status = DownloadStatus.Failed)
        assertTrue(failed.canChooseAnotherSource)
        assertTrue(failed.copy(status = DownloadStatus.Paused).canChooseAnotherSource)
        assertFalse(failed.copy(videoId = " ").canChooseAnotherSource)
        assertFalse(failed.copy(parentMetaId = "").canChooseAnotherSource)
        assertFalse(failed.copy(status = DownloadStatus.Downloading).canChooseAnotherSource)
        assertFalse(saved.canChooseAnotherSource)
    }
}
