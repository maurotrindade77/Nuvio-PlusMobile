package com.nuvio.app.core.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class PanelRefreshTest {
    @Test fun navigationIgnoresInitialVisitAndRepeatedRoutes() {
        val routes = NavigationReturn()
        assertFalse(routes.update(player = false, home = true))
        assertFalse(routes.update(player = false, home = true))
        assertFalse(routes.update(player = true, home = false))
        assertFalse(routes.update(player = true, home = false))
        assertTrue(routes.update(player = false, home = false))
        assertTrue(routes.update(player = false, home = true))
        assertFalse(routes.update(player = false, home = true))
        assertFalse(routes.update(player = true, home = false))
        assertTrue(routes.update(player = false, home = true))
    }

    @Test fun panelAndLibraryHaveSeparateBudgets() {
        val clock = TestTimeSource()
        val panel = PanelFreshness(clock)
        assertTrue(panel.due(1))
        panel.record(1)
        assertTrue(panel.due(2))
        clock += 899_999.milliseconds
        assertFalse(panel.due(1))
        clock += 1.milliseconds
        assertTrue(panel.due(1))
        val library = ProfilePullFreshness(1, 1000)
        assertTrue(library.isRecent(1, 120_999, 120_000))
        assertFalse(library.isRecent(1, 121_000, 120_000))
    }

    @Test fun oneFailureDoesNotRepeatOrSkipOtherPanelReads() = runTest {
        val calls = mutableListOf<String>()
        val errors = refreshPanel({ true },
            { calls += "settings"; error("unavailable") },
            { calls += "addons" },
            { calls += "catalogs" })
        assertEquals(1, errors)
        assertEquals(listOf("settings", "addons", "catalogs"), calls)
    }

    @Test fun logoutAndCancellationAbortTheRestOfThePass() = runTest {
        var current = true
        var reads = 0
        assertFailsWith<CancellationException> {
            refreshPanel({ current }, { current = false }, { reads++ }, { reads++ })
        }
        assertFailsWith<CancellationException> {
            refreshPanel({ true }, { throw CancellationException() }, { reads++ }, { reads++ })
        }
        assertEquals(0, reads)
    }

    @Test fun serverNumbersAreBoundedAndDoNotExposeIdentifiersOrSurviveReset() {
        ContentDiagnostics.clear()
        val timer = ContentDiagnostics.start()
        ContentDiagnostics.queue(timer, "private.invalid", 850, transport = false)
        ContentDiagnostics.queue(timer, "private.invalid", 150, transport = true)
        ContentDiagnostics.queue(timer, "private.invalid", 10, transport = true)
        assertEquals(ServerWait(1, 850, 150, 2), ContentDiagnostics.serverWaits.value.single())
        repeat(25) { ContentDiagnostics.queue(timer, "server$it", 5, transport = true) }
        assertEquals(20, ContentDiagnostics.serverWaits.value.size)
        ContentDiagnostics.clear()
        ContentDiagnostics.queue(timer, "late", 1, transport = true)
        assertTrue(ContentDiagnostics.serverWaits.value.isEmpty())
    }
}
