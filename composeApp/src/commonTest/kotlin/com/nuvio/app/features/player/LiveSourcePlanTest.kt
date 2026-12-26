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

    @Test fun switchMatchesExactBytesOrPriorPairWithoutCopyingRelativePosition() {
        val clips = List(5) { LiveSegment("id$it", it * 3000L, 3000, 0) }
        val mark = LiveHandoff(1000, 8000, false, clips[3], 400, clips.subList(1,3))
        val shifted = clips.drop(1).map { it.copy(start = it.start-3000) }
        assertEquals(6400L, mark.target(1200, shifted, 12000))
        val cuts = shifted.toMutableList()
        cuts[2] = cuts[2].copy(id = "new")
        assertEquals(6000L, mark.target(1200, cuts, 12000))
        cuts[2] = cuts[2].copy(discontinuity = 1)
        assertNull(mark.target(1200, cuts, 12000))
        assertNull(mark.target(14000, clips, 15000))
        assertNull(mark.target(1200, emptyList(), 15000))
        assertEquals(7000L, LiveHandoff(1000, 8000, true, null, 0, emptyList()).target(1200, emptyList(), 15000))
    }
}
