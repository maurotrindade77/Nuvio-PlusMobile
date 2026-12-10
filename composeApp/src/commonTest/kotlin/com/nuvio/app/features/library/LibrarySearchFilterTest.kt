package com.nuvio.app.features.library

import kotlin.test.Test
import kotlin.test.assertEquals

class LibrarySearchFilterTest {
    @Test
    fun matchesAccentsAndPreservesOrderInEachSavedList() {
        val items = listOf("Ação em São Paulo", "São Paulo à Noite", "The Moon").mapIndexed { i, title ->
            LibraryItem(i.toString(), "movie", title, savedAtEpochMs = 0L)
        }
        val sections = listOf(LibrarySection("saved", "Saved", items))
        assertEquals(items.take(2), filterLibrarySectionsByQuery(sections, "SÃO paulo").single().items)
        assertEquals(sections, filterLibrarySectionsByQuery(sections, " "))
        assertEquals(emptyList(), filterLibrarySectionsByQuery(sections, "ação moon"))
    }

    @Test
    fun verticalQueryPreservesSelectedListAndTypeWithNoMatches() {
        val saved = LibrarySection("mine", "Saved", listOf(
            LibraryItem("1", "movie", "Água", savedAtEpochMs = 0L),
        ))
        val other = LibrarySection("other", "Other", listOf(
            LibraryItem("2", "movie", "Terra", savedAtEpochMs = 1L),
        ))
        val projection = buildLibraryVerticalProjection(
            sections = listOf(saved, other),
            sourceMode = LibrarySourceMode.TRAKT,
            selectedSectionKey = saved.type,
            selectedType = "movie",
            sortOption = LibrarySortOption.DEFAULT,
        ).withTitleQuery("terra")
        assertEquals(saved.type, projection.selectedSectionKey)
        assertEquals("movie", projection.selectedType)
        assertEquals(listOf(saved, other), projection.availableSections)
        assertEquals(emptyList(), projection.entries)
    }
}
