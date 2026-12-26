package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamItem
import kotlin.test.*

class LiveSourcePlanTest {
    private fun item(name: String) = StreamItem(name = name, addonId = "addon:fixture", addonName = "Local",
        url = "https://fixtures.invalid/$name")

    @Test fun delayedLookupLeavesTheLastNineSecondsForRenewal() {
        assertNull(lookupDelayMs(4_999))
        assertEquals(2_000L, lookupDelayMs(5_000))
        assertEquals(29_207L, lookupDelayMs(38_207))
        assertEquals(42_804L, lookupDelayMs(51_804))
    }

    @Test fun aReservationIsSharedWithTerminalRenewalWithoutRejectingAHealthyLink() {
        var now = 29207L
        val renewal = PlaybackLinkRenewal { now }
        assertTrue(renewal.reserveLookup())
        now = 38174L
        assertFalse(renewal.begin("current"))
        assertTrue(renewal.accepts("current"))
        now = 89207L
        assertTrue(renewal.begin("current"))
        assertFalse(renewal.accepts("current#fragment"))
    }

    @Test fun localAndIndirectLinksAreNeverUsedForAutomaticLiveSwitching() {
        val clean = item("abc")
        assertEquals(clean.url, clean.safeLiveUrl())
        for (host in listOf("127.0.0.1", "localhost", "10.0.0.2", "169.254.169.254", "[::1]",
            "192.168.50.10", "172.20.2.4", "user@media.test", "home.local")) {
            assertNull(clean.copy(url = "https://$host/a").safeLiveUrl(), host)
        }
        assertNull(clean.copy(externalUrl = "https://example.com/").safeLiveUrl())
        assertNull(clean.copy(url = "http://example.com/").safeLiveUrl())
        assertNull(clean.copy(addonId = "plugin").safeLiveUrl())
    }

    @Test fun onlyOneAlternativeInAnIncident() {
        val plan = LiveSourcePlan()
        val reply = LiveChoices(item("one"), item("two"))
        assertNull(plan.second(1L, 1L))
        assertSame(reply.same, plan.first(reply, 50, 100, 1))
        assertSame(reply.alternate, plan.second(200, 1))
        assertNull(plan.second(300, 1))
        assertNull(plan.first(reply, 50, 300, 1))
        plan.stable()
        assertNull(plan.first(LiveChoices(null,reply.alternate), 350, 400, 1))
        assertTrue(plan.awaitingSecondFailure)
        plan.invalidate()
        assertNull(plan.second(500, 1))
    }

    @Test fun staleAndNetworkChangesInvalidateAlternatives() {
        val reply = LiveChoices(item("a"), item("b"))
        val plan = LiveSourcePlan()
        assertNull(plan.first(reply, 1000, 16_001, 4))
        assertFalse(plan.awaitingSecondFailure)
        plan.first(reply, 1000, 1200, 4)
        assertNull(plan.second(2000, 5))
        plan.stable()
        plan.first(reply, 1000, 1200, 4)
        assertNull(plan.second(31_001, 4))
    }

    @Test fun advancingDecodersPreventFalseLiveRecoveryButFrozenOutputStillExpires() {
        val monitor = LiveProgressWatchdog()
        repeat(45) { n ->
            assertFalse(monitor.shouldRecover(n*1000L, 0, true, true, n*30, n*48))
        }
        assertFalse(monitor.shouldRecover(63999, 0, true, true, 1320, 2112))
        assertTrue(monitor.shouldRecover(64000, 0, true, true, 1320, 2112))
    }

    @Test fun handoffUsesOnlyAProvenBoundaryAndRespectsUserDelay() {
        val clips = List(7) { LiveSegment("id$it", it * 3000L, 3000, 0) }
        val mark = LiveHandoff(1000, 8000, false, clips[3], 400, clips, true)
        val shifted = clips.drop(1).map { it.copy(start = it.start-3000) }
        assertEquals(6400L, mark.target(1200, shifted, 18000, 0, 3000))
        val cuts = shifted.take(2) + shifted.drop(2).map { it.copy(id = "new" + it.id) }
        fun choose(next: List<LiveSegment>, default: Long = 0) =
            mark.target(1200, next, next.size * 3000L, default, 3000)
        assertEquals(3000L, choose(cuts))
        assertNull(choose(cuts.take(3)))
        assertNull(choose(cuts, 3000))
        assertNull(choose(cuts + cuts.first()))
        assertNull(choose(cuts.mapIndexed { i, s -> if (i == 2) s.copy(discontinuity = 1) else s }))
        assertNull(choose(cuts.map { it.copy(whole = false) }))
        assertNull(mark.target(14000, clips, 21000, 0, 3000))
        val manual = LiveHandoff(0, 12000, true, clips[2], 500, clips, false)
        val changed = clips.take(2) + clips.drop(2).map { it.copy(id = "other" + it.id) }
        assertEquals(9000L, manual.target(1000, changed, 21000, 0, 3000))
        assertEquals(9000L, manual.target(1000, emptyList(), 21000, 0, 3000))
        val behind = LiveHandoff(0, 12000, false, clips[2], 500, clips, false)
        assertEquals(9000L, behind.target(1000, changed, 21000, 12000, 3000))
        assertNull(behind.target(1000, changed, 21000, 6000, 3000))
    }
}
