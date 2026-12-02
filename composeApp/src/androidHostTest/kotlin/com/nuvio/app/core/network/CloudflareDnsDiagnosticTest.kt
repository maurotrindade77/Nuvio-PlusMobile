package com.nuvio.app.core.network

// Adapted from Nuvio Native Legacy by Mauro Trindade (GPL-3.0), revision 8425838a2.

import com.nuvio.app.core.network.CloudflareDns.Probe
import com.nuvio.app.core.network.CloudflareDns.QueryReport
import com.nuvio.app.core.network.CloudflareDns.QueryStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class CloudflareDnsDiagnosticTest {
    private val workers = ArrayDeque<() -> Unit>()
    private val successful = Probe(
        QueryReport(QueryStatus.ADDRESSES, 0, 14),
        QueryReport(QueryStatus.ADDRESSES, 1, 28),
        28,
    )
    private var probe = successful
    private val diagnostic = DnsDiagnostic(launch = { workers.addLast(it) })
    private fun start() = diagnostic.start { probe }

    private fun assertSnapshot(attempt: Int, phase: DnsDiagnostic.Phase, result: Probe = Probe()) {
        assertEquals(DnsDiagnostic.Snapshot(attempt, phase, result), diagnostic.snapshots.value)
    }

    @Test fun allSixteenPairsHaveTheExpectedOutcome() {
        val statuses = listOf(QueryStatus.ADDRESSES, QueryStatus.NO_ADDRESSES, QueryStatus.TIMEOUT, QueryStatus.NO_RESPONSE)
        val working = DnsDiagnostic.Outcome.WORKING
        val partial = DnsDiagnostic.Outcome.PARTIAL
        val empty = DnsDiagnostic.Outcome.NO_ADDRESSES
        val failed = DnsDiagnostic.Outcome.NO_RESPONSE
        val expected = listOf(
            listOf(working, partial, partial, partial),
            listOf(partial, empty, partial, partial),
            listOf(partial, partial, failed, failed),
            listOf(partial, partial, failed, failed),
        )
        for ((row, a) in statuses.withIndex()) {
            for ((column, aaaa) in statuses.withIndex()) {
                val probe = Probe(QueryReport(a), QueryReport(aaaa))
                assertEquals("$a/$aaaa", expected[row][column], DnsDiagnostic.outcome(probe))
            }
        }
    }

    @Test fun repeatedTestsClearThePreviousResultAndAdvanceTheAttempt() {
        assertSnapshot(0, DnsDiagnostic.Phase.IDLE)
        start()
        start()
        assertSnapshot(1, DnsDiagnostic.Phase.RUNNING)
        assertEquals(1, workers.size)
        workers.removeFirst().invoke()
        assertSnapshot(1, DnsDiagnostic.Phase.DONE, successful)

        start()
        assertSnapshot(2, DnsDiagnostic.Phase.RUNNING)
        probe = Probe(
            QueryReport(QueryStatus.TIMEOUT, elapsedMs = 1040),
            QueryReport(QueryStatus.NO_ADDRESSES, 2, 22),
            1040,
        )
        workers.removeFirst().invoke()
        assertSnapshot(2, DnsDiagnostic.Phase.DONE, probe)
    }

    @Test fun aNetworkChangeInvalidatesResultsAndLateCompletions() {
        diagnostic.networkChanged()
        assertSnapshot(0, DnsDiagnostic.Phase.IDLE)
        start()
        diagnostic.networkChanged()
        assertEquals(
            DnsDiagnostic.Snapshot(1, DnsDiagnostic.Phase.NETWORK_CHANGED, inProgress = true),
            diagnostic.snapshots.value,
        )
        start()
        assertEquals(1, workers.size)
        workers.removeFirst().invoke()
        assertSnapshot(1, DnsDiagnostic.Phase.NETWORK_CHANGED)

        start()
        assertSnapshot(2, DnsDiagnostic.Phase.RUNNING)
        workers.removeFirst().invoke()
        assertSnapshot(2, DnsDiagnostic.Phase.DONE, successful)

        diagnostic.networkChanged()
        assertSnapshot(2, DnsDiagnostic.Phase.NETWORK_CHANGED)
    }
}
