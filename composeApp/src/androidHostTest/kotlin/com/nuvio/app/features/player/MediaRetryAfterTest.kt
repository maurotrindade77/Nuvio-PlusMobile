package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaRetryAfterTest {
    @Test
    fun liveMissShortensOnlyThirdWaitAfterWindowAdvancesAndStops() {
        val waits = SegmentRecovery()
        assertEquals(2000L, waits.delay(1, 1, 60, false))
        assertEquals(5000L, waits.delay(1, 2, 65, true))
        assertEquals(10000L, waits.delay(1, 3, 65, true))
        assertEquals(35_000L, waits.delay(1, 4, 65, true))
        assertNull(waits.delay(1, 5, 65, true))
        assertEquals(30_000L, waits.delay(2, 4, 65, true))
        assertEquals(15000L, waits.delay(2, 3, 65, true))
        waits.delay(3, 1, 60, true)
        waits.delay(3, 2, 65, true)
        assertEquals(15000L, waits.delay(3, 3, 70, true))
        assertEquals(15000L, waits.delay(3, 3, 65, false))
    }

    @Test
    fun deltaSecondsAndHttpDateAreUnderstood() {
        assertEquals(20_000L, retryAfterDelayMs("20", 0))
        assertEquals(30_000L, retryAfterDelayMs("Thu, 01 Jan 1970 00:00:30 GMT", 0))
        assertNull(retryAfterDelayMs("invalid", 0))
        assertNull(retryAfterDelayMs("-1", 0))
        assertTrue(retryAfterDelayMs("999999999999999999999", 0)!! > 1_000_000L)
    }

    @Test
    fun shorterResponseCannotDropAnExistingThrottlingDeadline() {
        var now = 10_000L
        val policy = MediaRetryAfter(clock = { now }, wallClock = { 0L })
        assertFalse(policy.observe(403, mapOf("Retry-After" to listOf("30"))))
        assertTrue(policy.observe(429, mapOf("retry-after" to listOf("30"))))
        now = 20_000L
        assertTrue(policy.observe(503, mapOf("Retry-After" to listOf("5"))))
        assertEquals(20_000L, policy.remainingMs())
        now = 40_000L
        assertEquals(0L, policy.remainingMs())
    }

    @Test
    fun lowRamUsesTheExistingLowMemoryBudgetEvenWhenPhysicalRamIsHigher() {
        val fourGb = 4L * 1024 * 1024 * 1024
        assertEquals(fourGb, ramForNativeBudget(fourGb, lowRam = false))
        assertEquals(fourGb / 2, ramForNativeBudget(fourGb, lowRam = true))
        assertEquals(0L, ramForNativeBudget(0L, lowRam = true))
    }
}
