package com.nuvio.app.core.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NavigationBarBackdropStateTest {
    @Test
    fun scrollLeavesBackdropPausedUntilMovementStops() = runTest {
        val state = NavigationBarBackdropState()
        backgroundScope.launch { state.observeIdle() }
        runCurrent()

        assertFalse(state.contentMoving)
        assertEquals(Offset.Zero, state.onPostScroll(Offset(0f, -20f), Offset.Zero, NestedScrollSource.UserInput))
        assertTrue(state.contentMoving)

        advanceTimeBy(150L)
        state.onPostScroll(Offset(0f, -10f), Offset.Zero, NestedScrollSource.SideEffect)
        advanceTimeBy(100L)
        assertTrue(state.contentMoving)

        advanceTimeBy(101L)
        runCurrent()
        assertFalse(state.contentMoving)
    }

    @Test
    fun unconsumedScrollAtTheEdgeDoesNotPauseBackdrop() {
        val state = NavigationBarBackdropState()
        assertEquals(Offset.Zero, state.onPostScroll(Offset.Zero, Offset(0f, 20f), NestedScrollSource.UserInput))
        assertFalse(state.contentMoving)
    }
}
