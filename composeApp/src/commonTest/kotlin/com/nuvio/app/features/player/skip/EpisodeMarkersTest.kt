package com.nuvio.app.features.player.skip

import kotlin.test.*

class EpisodeMarkersTest {
    private val reply = IntroDbSegmentsResponse(
        imdbId = "tt123", season = 1, episode = 2,
        intro = IntroDbSegment(startMs = 4000L, endMs = 14500L),
        recap = IntroDbSegment(startSec = 0.0, endSec = 4.0),
        outro = IntroDbSegment(startSec = 1200.0, endSec = 1500.0),
        postCredits = IntroDbSegment(startMs = 1395000L, endMs = 1489000L),
    )

    @Test fun keepsSceneAndStopsAtItsBeginning() {
        val marks = reply.episodeIntervals("tt123", 1, 2).associateBy { it.type }
        assertEquals(14.5, marks.getValue("intro").endTime)
        assertEquals(4.0, marks.getValue("recap").endTime)
        assertEquals(1395.0, marks.getValue("outro").endTime)
        assertEquals(1489.0, marks.getValue("post-credits").endTime)
    }

    @Test fun invalidIntervalsAndOtherEpisodesCannotChangeCurrentPlayback() {
        assertTrue(reply.episodeIntervals("tt124", 1, 2).isEmpty())
        assertTrue(reply.episodeIntervals("tt123", 2, 2).isEmpty())
        assertTrue(reply.episodeIntervals("tt123", 1, 3).isEmpty())
        val invalid = reply.copy(intro = IntroDbSegment(startSec = -1.0, endSec = 0.1))
        assertTrue(invalid.episodeIntervals("tt123", 1, 2).none { it.type == "intro" })
    }

    @Test fun unusableCreditsFallBackToUserThreshold() {
        fun visible(start: Double, position: Long) = PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
            position, 2_400_000, listOf(SkipInterval(start, 2500.0, "outro", "fixture")),
            NextEpisodeThresholdMode.PERCENTAGE, 98f, 1f,
        )
        for (start in listOf(2400.0, 2460.0, Double.NaN)) {
            assertFalse(visible(start, 2_351_000))
            assertTrue(visible(start, 2_352_000))
        }
        assertFalse(visible(2390.0, 2_352_000))
        assertTrue(visible(2390.0, 2_390_000))
        assertFalse(reply.matchesEpisode("tt123", 1, 3))
        assertTrue(reply.matchesEpisode("tt123", 1, 2))
    }
}
