package com.nuvio.app.features.addons

import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest

class AddonReadsTest {
    @Test fun lastReaderOwnsCancellationAndProfilesAreIndependent() = runTest {
        val starts = kotlinx.coroutines.channels.Channel<String>(8)
        val ended = kotlinx.coroutines.channels.Channel<Unit>(8)
        val reads = AddonReads { url, refresh ->
            starts.send("$url/$refresh")
            try { awaitCancellation() } finally { ended.trySend(Unit) }
        }
        fun reader(id: Int, force: Boolean = false) = async(start = CoroutineStart.UNDISPATCHED) {
            reads.get(id, "metadata", force)
        }
        val a = reader(1)
        val b = reader(1)
        val c = reader(2)
        val d = reader(1, true)
        assertEquals(listOf("metadata/false", "metadata/false", "metadata/true"), List(3) { starts.receive() }.sorted())
        a.cancelAndJoin()
        assertTrue(ended.tryReceive().isFailure)
        listOf(b, c, d).forEach { it.cancelAndJoin() }
        repeat(3) { ended.receive() }
        assertTrue(starts.tryReceive().isFailure)
    }

    @Test fun aReusedProfileIndexCannotJoinAnEarlierSession() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reads = AddonReads { _, _ ->
            if (started.complete(Unit)) {
                release.await()
                "old"
            } else "new"
        }
        val first = async { reads.get(1, "same", false) }
        started.await()
        reads.invalidate()
        try {
            assertEquals("new", reads.get(1, "same", false))
        } finally {
            release.complete(Unit)
        }
        assertEquals("old", first.await())
    }
}
