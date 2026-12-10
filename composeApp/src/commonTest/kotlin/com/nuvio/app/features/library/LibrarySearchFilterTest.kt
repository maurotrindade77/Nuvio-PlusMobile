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
}
