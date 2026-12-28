package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals

class TvChannelRequestsTest {
    private var time = 0L
    private val requests = TvChannelRequests { time }
    private val main = "https://tv.example.test/a/manifest.json"

    @Test
    fun quickTapsCannotExtendTheWaitOrBlockAnotherServer() {
        assertEquals(0L, requests.reserve(1, main, "a"))
        time += 100
        assertEquals(700L, requests.reserve(1, "https://TV.example.test:443/b/manifest.json", "b"))
        assertEquals(0L, requests.reserve(1, "https://other.example.test/b/manifest.json", "b"))
        assertEquals(0L, requests.reserve(2, main, "b"))
        time += 699
        assertEquals(1L, requests.reserve(1, main, "b"))
        time++
        assertEquals(0L, requests.reserve(1, main, "b"))
    }

    @Test
    fun distinctLimitIsSlidingAndExistingChannelsDoNotUseNewSlots() {
        repeat(18) {
            assertEquals(0L, requests.reserve(1, main, "id:$it"))
            time += 800
        }
        assertEquals(45_600L, requests.reserve(1, main, "new"))
        assertEquals(0L, requests.reserve(1, main, "id:1"))
        time = 59_999
        assertEquals(1L, requests.reserve(1, main, "new"))
        time++
        assertEquals(0L, requests.reserve(1, main, "new"))
        time += 800
        assertEquals(800L, requests.reserve(1, main, "another"))
        time += 800
        assertEquals(0L, requests.reserve(1, main, "another"))
    }
}
