package com.nuvio.app.features.player

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OfflineNextEpisodeTest {
    private fun episode(season: Int, number: Int) = MetaVideo(
        id = "series:$season:$number", title = "Part $number", season = season, episode = number,
    )

    private val finale = episode(1, 3)
    private val premiere = episode(2, 1)
    private val saved = listOf(premiere, finale)
    private val catalogue = listOf(episode(1, 1), episode(1, 2), finale, premiere)

    @Test
    fun verifiedSeasonBoundaryReturnsTheSavedRowWithoutCatalogueStreams() {
        val cached = premiere.copy(
            title = "New label",
            streams = listOf(StreamItem(url = "https://example.invalid/media", addonId = "id", addonName = "Test")),
        )
        val result = saved.nextSavedEpisode(1, 3, listOf(cached, finale, episode(1, 1), episode(1, 2)))
        assertSame(premiere, result)
        assertTrue(premiere.streams.isEmpty())
    }

    @Test
    fun gapsConflictsAndIncompleteMetadataCannotAuthorizeASeasonJump() {
        val incomplete = listOf(
            emptyList(),
            catalogue.drop(1),
            catalogue + episode(1, 4),
            catalogue + episode(1, 2),
            catalogue + premiere,
            catalogue + episode(2, 0),
            catalogue.dropLast(1) + premiere.copy(available = false),
            catalogue.dropLast(1) + premiere.copy(id = "other"),
            catalogue.map { if (it == finale) it.copy(id = "other") else it },
        )
        for (snapshot in incomplete) assertNull(saved.nextSavedEpisode(1, 3, snapshot))
        assertNull((saved + episode(1, 5)).nextSavedEpisode(1, 3, catalogue))
        assertNull(listOf(finale).nextSavedEpisode(1, 3, catalogue))
        assertNull(listOf(premiere).nextSavedEpisode(1, 3, catalogue))
        val specials = listOf(episode(0, 1), episode(1, 1))
        assertNull(specials.nextSavedEpisode(0, 1, specials))
    }

    @Test
    fun sameSeasonDoesNotDependOnAnOnlineCatalogue() {
        val next = episode(1, 4)
        assertSame(next, (saved + next).nextSavedEpisode(1, 3))
        assertSame(next, (saved + next).nextSavedEpisode(1, 3, catalogue))
        assertNull(saved.nextSavedEpisode(1, 3))
    }

    @Test
    fun cachedPremiereDateAppliesOnlyToTheMatchingSeasonEpisodeAndId() {
        val future = premiere.copy(released = "9999-12-31")
        val reusedId = finale.copy(id = premiere.id, released = "2010-01-01")
        val dates = listOf(reusedId, future)
        val release = premiere.releaseFromCatalogue(dates)
        assertEquals(future.released, release)
        assertFalse(PlayerNextEpisodeRules.hasEpisodeAired(release))
        assertTrue(PlayerNextEpisodeRules.hasEpisodeAired(reusedId.copy(released = null).releaseFromCatalogue(dates)))
        assertNull(premiere.copy(id = "other").releaseFromCatalogue(dates))
        assertNull(premiere.copy(episode = 2).releaseFromCatalogue(dates))
        assertNull(premiere.releaseFromCatalogue(emptyList()))
    }
}
