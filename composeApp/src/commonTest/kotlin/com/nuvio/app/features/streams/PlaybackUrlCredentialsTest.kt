package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackUrlCredentialsTest {
    @Test
    fun detectsCommonExpiringCredentialParameters() {
        assertTrue("https://example.com/playlist/1234.m3u8?token=abc&expires=1234".hasLikelyExpiringPlaybackCredentials())
        assertTrue("https://example.com/proxy?ext=m3u8&t=abc".hasLikelyExpiringPlaybackCredentials())
        assertTrue("https://example.com/video.mp4?expiresIn=300&signature=sig".hasLikelyExpiringPlaybackCredentials())
    }

    @Test
    fun ignoresStableFormatHints() {
        assertFalse("https://example.com/proxy?ext=m3u8".hasLikelyExpiringPlaybackCredentials())
        assertFalse("https://example.com/video.mp4?quality=1080p&format=mp4".hasLikelyExpiringPlaybackCredentials())
        assertFalse("https://example.com/video.mkv?api_key=static".hasLikelyExpiringPlaybackCredentials())
    }

    @Test
    fun acceptsOnlyOnePastAbsoluteExpiry() {
        val now = 1_800_000_000_000L
        val url = "https://example.test/stream"
        assertTrue("$url?expires=1799999900".hasExpiredPlaybackTimestamp(now))
        assertTrue("$url?exp=1799999900999".hasExpiredPlaybackTimestamp(now))
        assertFalse("$url?exp=1800000001".hasExpiredPlaybackTimestamp(now))
        assertFalse("$url?expires=1799999900&exp=1800000001".hasExpiredPlaybackTimestamp(now))
        assertFalse("$url?token=1799999900&expires_in=30".hasExpiredPlaybackTimestamp(now))
        assertFalse("$url#player?expires=1799999900".hasExpiredPlaybackTimestamp(now))
    }
}
