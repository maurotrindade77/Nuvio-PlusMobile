package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaRetryAfterTest {
    @Test
    fun deltaSecondsAndHttpDateAreUnderstood() {
        assertEquals(20_000L, retryAfterDelayMs("20", 0))
        assertEquals(30_000L, retryAfterDelayMs("Thu, 01 Jan 1970 00:00:30 GMT", 0))
        assertNull(retryAfterDelayMs("invalid", 0))
        assertNull(retryAfterDelayMs("-1", 0))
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
