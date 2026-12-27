package com.nuvio.app.core.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContentSyncTest {
    @Test
    fun overlappingActivityDrainsOnlyMissingWorkOnceInEitherOrder() = runBlocking {
        for (first in ActivityDomain.entries) {
            val gate = ProfileSyncRequestGate()
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val done = CompletableDeferred<Unit>()
            val calls = mutableListOf<Set<ActivityDomain>>()
            fun request(domains: Set<ActivityDomain>) =
                gate.launch(this, 1, ProfileSyncRequestKind.Activity, domains) { requested ->
                    calls += requested
                    if (calls.size == 1) {
                        started.complete(Unit)
                        finish.await()
                    } else {
                        done.complete(Unit)
                    }
                }
            withTimeout(5_000) {
                request(setOf(first))
                started.await()
                repeat(6) { request(ActivityDomain.entries.toSet()) }
                assertEquals(listOf(setOf(first)), calls)
                finish.complete(Unit)
                done.await()
                assertEquals(listOf(setOf(first), ActivityDomain.entries.toSet() - first), calls)
            }
            gate.cancel()
        }
    }

    @Test
    fun noTrailingActivityAcrossAccountsOrProfiles() = runBlocking {
        for (replace in listOf(false, true)) {
            val gate = ProfileSyncRequestGate()
            val started = CompletableDeferred<Unit>()
            val calls = mutableListOf<Int>()
            gate.launch(this, 1, ProfileSyncRequestKind.Activity, setOf(ActivityDomain.Watch)) {
                calls += 1
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
            }
            started.await()
            gate.launch(this, 1, ProfileSyncRequestKind.Activity) { calls += 1 }
            if (replace) gate.launch(this, 2) { calls += 2 } else gate.cancel()
            yield()
            assertEquals(if (replace) listOf(1, 2) else listOf(1), calls)
            gate.cancel()
        }
    }

    @Test
    fun timingIsBoundedAndDoesNotCrossResets() {
        ContentDiagnostics.clear()
        val previous = ContentDiagnostics.start()
        repeat(25) { ContentDiagnostics.sync(previous, ContentOperation.Watch, 0) }
        assertEquals(20, ContentDiagnostics.recent.value.size)
        ContentDiagnostics.clear()
        ContentDiagnostics.home(previous, 10, 4, 0, 0)
        assertTrue(ContentDiagnostics.recent.value.isEmpty())
    }
}
