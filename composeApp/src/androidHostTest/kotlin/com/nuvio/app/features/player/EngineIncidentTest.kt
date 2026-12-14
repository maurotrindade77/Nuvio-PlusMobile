package com.nuvio.app.features.player

import kotlin.test.*

class EngineIncidentTest {
    private val mpv = AndroidPlaybackEngine.Libmpv
    private val exo = AndroidPlaybackEngine.ExoPlayer
    private fun sample(second: Int) = PlayerPlaybackSnapshot(
        isPlaying = true, isLoading = false, positionMs = second * 1000L,
        renderedFrames = second * 24, renderedAudio = second * 48,
    )

    @Test fun repeatedErrorsWaitForStablePlaybackAndStopAtSessionLimit() {
        val incident = EngineIncident()
        for ((i, target) in listOf(mpv, exo).withIndex()) {
            assertTrue(incident.begin(target))
            for (n in 0..15) {
                assertFalse(incident.begin(target.switchTarget))
                assertFalse(incident.observe(target.switchTarget, sample(n), true, n * 1000L))
                assertEquals(n == 15, incident.observe(target, sample(n), true, (i * 30 + n) * 1000L))
            }
        }
        assertTrue(incident.begin(mpv))
        for (n in 0..60) assertFalse(incident.observe(mpv, sample(n), true, n * 1000L))
        assertFalse(incident.begin(exo))
    }

    @Test fun pauseSeekBufferingFrozenTrackAndWallTimeCannotRearm() {
        val incident = EngineIncident()
        assertTrue(incident.begin(mpv))
        for (n in 0..100) {
            val s = when (n % 10) {
                0 -> sample(n).copy(isPlaying = false)
                1 -> sample(900)
                2 -> sample(n).copy(isLoading = true)
                3 -> sample(n).copy(renderedFrames = 0)
                else -> sample(n)
            }
            assertFalse(incident.observe(mpv, s, n % 10 != 5, n * 1000L))
        }
        assertFalse(incident.begin(exo))
    }
}
