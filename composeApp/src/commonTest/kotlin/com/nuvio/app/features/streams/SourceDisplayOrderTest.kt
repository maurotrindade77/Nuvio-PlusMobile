package com.nuvio.app.features.streams

import kotlin.test.*

class SourceDisplayOrderTest {
    @Test fun lateResultsKeepTheSelectionButUseNewData() {
        val previous = listOf("one", "two", "removed")
        val batch = List(140) { "late$it" to it } + listOf("two" to 900, "one" to 800)
        val display = preserveDisplayedOrder(previous, batch) { it.first }
        assertEquals(listOf("one" to 800, "two" to 900), display.take(2))
        assertEquals(batch.take(140), display.drop(2))
        assertEquals(batch, preserveDisplayedOrder(emptyList(), batch) { it.first })
    }
}
