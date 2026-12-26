package com.nuvio.app.features.player

/** One remote Media3 item. Never open a second source to probe playback. */
internal class OpeningMonitor(timeoutSeconds: Int) {
    enum class Action { Wait, Reopen, Ask, Fallback, Confirmed }
    private val loadingLimit = maxOf(12_000L, timeoutSeconds * 1000L)
    private var started = -1L
    private var lastProgress = -1L
    private var previous = -1L
    private var lastPosition = 0L
    private var lastBuffer = 0L
    private var lastAudio = 0
    private var lastVideo = 0
    private var advances = 0
    private var advanced = 0L
    private var retried = false
    var action = Action.Wait
        private set

    fun interrupt() {
        started = -1L
        previous = -1L
        advances = 0
        advanced = 0
    }

    fun sample(
        now: Long, ready: Boolean, frame: Boolean, position: Long, buffered: Long, audio: Int, video: Int,
    ): Action {
        if (action == Action.Confirmed) return action
        if (previous >= 0 && now - previous < 450) return Action.Wait
        if (previous < 0 || now - previous > 2500) {
            interrupt()
            lastProgress = now
            started = now
        } else {
            val delta = position - lastPosition
            if (ready && frame && delta in 1..2500) {
                advances++
                advanced += delta
                if (advances >= 2 && advanced >= 250) {
                    action = Action.Confirmed
                    return action
                }
            } else {
                advances = 0
                advanced = 0
            }
            if (delta > 0 || audio > lastAudio || video > lastVideo || !ready && buffered > lastBuffer) {
                lastProgress = now
            }
        }
        previous = now
        lastPosition = position
        lastBuffer = buffered
        lastAudio = audio
        lastVideo = video
        if (action == Action.Ask || action == Action.Fallback) return Action.Wait
        // A changing buffer is not a freeze. Bound partial output with a manual choice.
        if (now - lastProgress >= if (ready) 12_000L else loadingLimit) {
            if (!retried) {
                retried = true
                interrupt()
                return Action.Reopen
            }
            action = if (ready || frame) Action.Ask else Action.Fallback
        } else if (now - started >= 2 * loadingLimit) {
            action = Action.Ask
        }
        return action
    }
}
