package com.nuvio.app.features.player

/**
 * Lives as long as the selected source, across controller replacements. A seek or
 * a wall-clock timer alone must never buy a new automatic engine switch.
 */
internal class EngineIncident {
    private var switches = 0
    private var target: AndroidPlaybackEngine? = null
    private var previous: PlayerPlaybackSnapshot? = null
    private var previousTime = 0L
    private var progress = 0L

    fun begin(destination: AndroidPlaybackEngine): Boolean {
        if (target != null || switches >= 3) return false
        switches++
        target = destination
        previous = null
        progress = 0
        return true
    }

    fun observe(engine: AndroidPlaybackEngine?, sample: PlayerPlaybackSnapshot, permitted: Boolean, now: Long): Boolean {
        if (target == null || engine != target || switches >= 3) return false
        val audio = sample.audioPtsMs ?: sample.renderedAudio.toLong()
        val video = sample.estimatedFrame ?: sample.renderedFrames
        if (!permitted || !sample.isPlaying || sample.isLoading || sample.isOpening || sample.isEnded ||
            sample.sourceInterrupted || audio < 0 || video < 0) {
            previous = null
            progress = 0
            return false
        }
        val last = previous
        val elapsed = now - previousTime
        if (last != null) {
            val delta = sample.positionMs - last.positionMs
            if (elapsed !in 0L..2000L || delta < 0 || delta > elapsed * sample.playbackSpeed + 250) {
                progress = 0
            } else if (audio > (last.audioPtsMs ?: last.renderedAudio.toLong()) &&
                video > (last.estimatedFrame ?: last.renderedFrames) && delta > 0) {
                progress += minOf(delta, elapsed)
            } else if (elapsed < 500 && delta == 0L) {
                // Duplicate property callbacks between regular snapshots.
                return false
            } else {
                progress = 0
            }
        }
        previous = sample
        previousTime = now
        if (progress < 15000) return false
        target = null
        previous = null
        return true
    }
}
