package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackRepairBudgetTest {
    @Test
    fun bufferingAndSeekingDoNotRearmUntilPlaybackActuallyAdvances() {
        val budget = PlaybackRepairBudget(limit = 1)
        assertTrue(budget.tryBegin())
        repeat(40) { budget.observe(3_000, playing = false) }
        assertFalse(budget.tryBegin())
        budget.observe(3_000, playing = true)
        budget.observe(60_000, playing = true)
        assertFalse(budget.tryBegin())
        repeat(15) { second -> budget.observe(61_000L + second * 1_000, playing = true) }
        assertTrue(budget.tryBegin())
    }

    @Test
    fun directedLinkRenewalAllowsTwoUniqueLinksUntilAStableIncidentBoundary() {
        var now = 0L
        val renewal = PlaybackLinkRenewal { now }
        assertTrue(renewal.begin("A"))
        assertFalse(renewal.accepts("A#other-fragment"))
        assertTrue(renewal.accepts("B"))
        now = 59_999
        assertFalse(renewal.begin("B"))
        now++
        assertTrue(renewal.begin("B"))
        assertFalse(renewal.accepts("A"))
        assertTrue(renewal.accepts("C"))
        assertFalse(renewal.begin("C"))
        repeat(16) { second -> renewal.observe(second * 1_000L, playing = true) }
        assertFalse(renewal.begin("C"))
        now += 60_000
        assertTrue(renewal.begin("C"))
    }

    @Test
    fun newSourceInTheSameEpisodeKeepsTheCooldownButNewEpisodeResetsIt() {
        val renewal = PlaybackLinkRenewal { 0L }
        assertTrue(renewal.begin("A"))
        renewal.reset()
        assertFalse(renewal.begin("B"))
        renewal.resetSession()
        assertTrue(renewal.begin("B"))
    }
}
