package com.nuvio.app.core.network

// Adapted from Nuvio Native Legacy by Mauro Trindade (GPL-3.0), revision 8425838a2.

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
    private val diagnostic = DnsDiagnostic({ probe }, { workers.addLast(it) })

    private fun assertSnapshot(attempt: Int, phase: DnsDiagnostic.Phase, result: Probe = Probe()) {
        assertEquals(DnsDiagnostic.Snapshot(attempt, phase, result), diagnostic.snapshots.value)
    }

    @Test fun outcomesDistinguishMissingAnswersAndValidEmptyReplies() {
        val address = QueryReport(QueryStatus.ADDRESSES, 0)
        val empty = QueryReport(QueryStatus.NO_ADDRESSES, 1)
        val timeout = QueryReport(QueryStatus.TIMEOUT)
        val cases = mapOf(
            successful to DnsDiagnostic.Outcome.WORKING,
            Probe(aaaa = address) to DnsDiagnostic.Outcome.PARTIAL,
            Probe(address, empty) to DnsDiagnostic.Outcome.PARTIAL,
            Probe(empty, empty) to DnsDiagnostic.Outcome.NO_ADDRESSES,
            Probe(timeout, empty) to DnsDiagnostic.Outcome.NO_ADDRESSES,
            Probe(aaaa = timeout) to DnsDiagnostic.Outcome.NO_RESPONSE,
            Probe() to DnsDiagnostic.Outcome.NO_RESPONSE,
        )
        cases.forEach { (probe, expected) -> assertEquals(expected, DnsDiagnostic.outcome(probe)) }
    }

    @Test fun repeatedTestsClearThePreviousResultAndAdvanceTheAttempt() {
        assertSnapshot(0, DnsDiagnostic.Phase.IDLE)
        diagnostic.start()
        diagnostic.start()
        assertSnapshot(1, DnsDiagnostic.Phase.RUNNING)
        assertEquals(1, workers.size)
        workers.removeFirst().invoke()
        assertSnapshot(1, DnsDiagnostic.Phase.DONE, successful)

        diagnostic.start()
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
        diagnostic.start()
        diagnostic.networkChanged()
        assertSnapshot(1, DnsDiagnostic.Phase.NETWORK_CHANGED)

        diagnostic.start()
        workers.removeFirst().invoke()
        assertSnapshot(2, DnsDiagnostic.Phase.RUNNING)
        workers.removeFirst().invoke()
        assertSnapshot(2, DnsDiagnostic.Phase.DONE, successful)

        diagnostic.networkChanged()
        assertSnapshot(2, DnsDiagnostic.Phase.NETWORK_CHANGED)
    }
}
import com.nuvio.app.core.network.CloudflareDns.Probe
import com.nuvio.app.core.network.CloudflareDns.QueryReport
import com.nuvio.app.core.network.CloudflareDns.QueryStatus
