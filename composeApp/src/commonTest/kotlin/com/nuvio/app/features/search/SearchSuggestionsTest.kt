package com.nuvio.app.features.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SearchSuggestionsTest {
    @Test
    fun combinesLocalFirstWithoutDuplicateOrCurrentQuery() {
        assertEquals(
            listOf("O Céu de Lisboa", "Céu Azul", "Céu Aberto"),
            mergeSearchSuggestions("ceu", listOf("O Céu de Lisboa", "Céu Azul", "Another"),
                listOf("CEU AZUL", "Céu", "Céu Aberto")),
        )
        assertTrue(mergeSearchSuggestions("", listOf("History"), listOf("Old request")).isEmpty())
    }
}
