package com.nuvio.app.features.player

import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NextEpisodeSourceTest {
    private fun group(id: String) = AddonStreamGroup("Provider", id, listOf(StreamItem(addonName = "Provider", addonId = id)))

    private val groups = listOf(group("first"), group("last-played"), group("third"))

    @Test
    fun prefersExactInstanceWithoutDroppingOtherCandidates() {
        assertEquals("last-played", groups.selectNextEpisodeStream("last-played") { it.last() }?.addonId)
        assertEquals(listOf("last-played", "first", "third"), groups.nextEpisodeStreams("last-played").map { it.addonId })
        assertEquals("first", groups.selectNextEpisodeStream(null) { it.first() }?.addonId)
    }

    @Test
    fun fallsBackIfPreviousSourceIsMissingLoadingOrRejectedByFilters() {
        val loading = listOf(group("first"), AddonStreamGroup("Provider", "pending", emptyList(), isLoading = true))
        assertEquals("first", loading.selectNextEpisodeStream("pending") { it.first() }?.addonId)
        assertEquals("first", groups.selectNextEpisodeStream("missing") { it.first() }?.addonId)
        val eligible = groups.selectNextEpisodeStream("last-played") { rows -> rows.firstOrNull { it.addonId == "third" } }
        assertEquals("third", eligible?.addonId)
        assertNull(groups.selectNextEpisodeStream("last-played") { null })
        assertNull(emptyList<AddonStreamGroup>().selectNextEpisodeStream("last-played") { error("empty") })
    }
}
