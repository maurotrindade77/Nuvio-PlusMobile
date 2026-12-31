package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.findIn
import com.nuvio.app.features.player.nextSavedEpisode
import com.nuvio.app.features.player.savedEpisodesFor
import com.nuvio.app.features.player.skip.NextEpisodeInfo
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

    @Test
    fun exactSeasonAndEpisodeTakePrecedenceOverSharedProviderIds() {
        val first = episode(1, 1).copy(videoId = "reused")
        val second = episode(2, 1).copy(videoId = "reused")
        val other = second.copy(parentMetaId = "other")
        val library = listOf(other, first, second)
        assertEquals(second, library.matchDownloadedVideo("show", 2, 1, "reused") { it.isPlayable })
        assertEquals(second, library.matchDownloadedVideo("show", 2, 1, "changed") { it.isPlayable })
        assertNull(library.matchDownloadedVideo("show", 2, 2, "reused") { true })
        assertNull(library.matchDownloadedVideo("other-show", 2, 1, "reused") { true })
        assertNull(library.matchDownloadedVideo("show", null, null, "reused") { true })
        assertNull(library.matchDownloadedVideo("show", 2, 1, "reused") { it != second })
    }

    @Test
    fun savedEpisodeListUsesCompletedItemsWithoutLeakingCredentialsOrOtherSeries() {
        val first = episode(2, 1).copy(episodeTitle = "Aula", videoId = "reused")
        val second = episode(2, 2).copy(episodeTitle = "Fim", videoId = "reused")
        val local = listOf(
            second, first, first.copy(id = "duplicate"),
            first.copy(id = "missing", episodeNumber = 3, localFileUri = ""),
            first.copy(parentMetaId = "other", episodeNumber = 4),
            first.copy(status = DownloadStatus.Downloading, episodeNumber = 5),
            first.copy(status = DownloadStatus.Failed, episodeNumber = 6),
        ).savedEpisodesFor("show")
        assertEquals(listOf("Aula", "Fim"), local.map { it.title })
        assertTrue(local.all { it.streams.isEmpty() })
        assertFalse(local.toString().contains(first.sourceUrl))
        assertFalse(local.toString().contains("Bearer"))
        val info = NextEpisodeInfo("reused", 2, 2, "Fim", null, null, null, true, false, null)
        assertEquals(local[1], info.findIn(local))
        assertEquals(local[1], local.nextSavedEpisode(2, 1))
        assertNull(info.copy(season = 3).findIn(local))
    }

    @Test
    fun aSparseOfflineListNeverSkipsAnEpisodeOrInventsASeasonBoundary() {
        val local = listOf(episode(1, 1), episode(1, 3), episode(2, 1))
            .map { it.copy(episodeTitle = it.id) }.savedEpisodesFor("show")
        assertNull(local.nextSavedEpisode(1, 1))
        assertNull(local.nextSavedEpisode(1, 2))
        assertNull(local.nextSavedEpisode(1, 3))
        assertNull(local.nextSavedEpisode(2, 1))
    }

    @Test
    fun searchMatchesAccentsSourceAndExactEpisodeNumberAcrossASeason() {
        val all = (1..23).map {
            episode(2, it).copy(title = "A Academia", episodeTitle = "A lição", providerName = "Fênix Plus")
        }.reversed()
        for (term in listOf("t2 e1", "S02E01", "T2E1", "fenix E01 licao", "academia e1")) {
            assertEquals(listOf(all.last()), all.searchDownloads(term))
        }
        assertEquals((1..23).toList(), all.searchDownloads("t02").map { it.episodeNumber })
        assertTrue(all.searchDownloads("T1E1").isEmpty())
        assertEquals(all, all.searchDownloads(" "))
    }

    @Test
    fun searchExcludesHeadersLocationsAndSuspiciousProviderLabels() {
        val item = episode(1, 1).copy(providerName = "https://test.invalid/?token=sensitive")
        for (term in listOf("sensitive", "Bearer", "example.com", "mkv")) {
            assertTrue(listOf(item).searchDownloads(term).isEmpty())
        }
    }

    @Test
    fun continueFilterUsesRecencyAndExcludesMissingAndWatchedEpisodes() {
        val episodes = (1..5).map { episode(1, it) }
        val statuses = episodes.associate { it.id to DownloadWatchStatus(
            progress = 0.4f, lastUpdatedEpochMs = it.episodeNumber!!.toLong(), isWatched = it == episodes[3],
        ) }
        val items = episodes + episode(1, 6).copy(localFileUri = null)
        val missing = setOf(episodes[4].id)
        assertEquals(episodes.take(3).reversed(), items.filteredDownloads(DownloadFilter.Continue, statuses, missing))
        assertEquals(listOf(episodes[3]), items.filteredDownloads(DownloadFilter.Watched, statuses, missing))
        assertEquals(items, items.filteredDownloads(DownloadFilter.All, statuses, missing))
    }

    @Test
    fun unstartedFilterRespectsSearchSeasonAndSortsEpisodeNumbers() {
        val items = listOf(episode(2, 10), episode(1, 2), episode(2, 1), episode(2, 2), episode(2, 9))
            .map { it.copy(title = "Academia") }
        val statuses = items.associate { it.id to DownloadWatchStatus(isWatched = it.episodeNumber == 1) }
        val results = items.searchDownloads("T2").filteredDownloads(DownloadFilter.Unstarted, statuses, setOf("s2e9"))
        assertEquals(listOf(items[3], items[0]), results)
    }

    @Test
    fun transferFiltersIgnoreStaleWatchProgress() {
        val paused = episode(2, 1).copy(status = DownloadStatus.Paused)
        val failed = episode(2, 2).copy(status = DownloadStatus.Failed)
        val active = episode(2, 3).copy(status = DownloadStatus.Downloading)
        val items = listOf(paused, active, failed)
        val statuses = items.associate { it.id to DownloadWatchStatus(progress = 0.5f) }
        assertEquals(listOf(paused), items.filteredDownloads(DownloadFilter.Paused, statuses, emptySet()))
        assertEquals(listOf(failed), items.filteredDownloads(DownloadFilter.Failed, statuses, emptySet()))
        assertEquals(listOf(active), items.filteredDownloads(DownloadFilter.Downloading, statuses, emptySet()))
        assertTrue(items.filteredDownloads(DownloadFilter.Continue, statuses, emptySet()).isEmpty())
    }

    @Test
    fun seasonGapsCoverOnlyInternalMissingSavedEpisodes() {
        val saved = listOf(7, 3, 7, 1).map { episode(2, it) }
        val pending = episode(2, 2).copy(status = DownloadStatus.Downloading)
        val items = saved + pending + episode(2, 5).copy(localFileUri = "")
        assertEquals("E2, E4–E6", items.missingSavedEpisodeRanges().episodeGapLabel())
        assertEquals("E4–E6", saved.take(3).missingSavedEpisodeRanges().episodeGapLabel())
        assertTrue((saved + episode(1, 1)).missingSavedEpisodeRanges().isEmpty())
        assertTrue((saved + episode(2, 9).copy(parentMetaId = "other")).missingSavedEpisodeRanges().isEmpty())
        assertTrue(listOf(episode(0, 1), episode(0, 3)).missingSavedEpisodeRanges().isEmpty())
    }

    @Test
    fun sparseSeriesUseBoundedGapLabels() {
        val saved = listOf(1, 3, 5, 7, 9, Int.MAX_VALUE).map { episode(1, it) }
        val gaps = saved.missingSavedEpisodeRanges()
        assertEquals(10 until Int.MAX_VALUE, gaps.last())
        assertEquals("E2, E4, E6, E8, …", gaps.episodeGapLabel())
    }
}
