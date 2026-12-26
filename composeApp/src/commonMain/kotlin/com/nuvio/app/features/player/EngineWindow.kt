package com.nuvio.app.features.player

import com.nuvio.app.LIVE_PREFIX

/** One player runtime. MPV can omit the live flag that Media3 reported before a switch.
 * Window-relative offsets expire while the other engine is running. A zero here clears
 * any pending VOD seek and lets the new engine choose its live starting point. */
internal class EngineWindow {
    private var live: PlaybackKey? = null

    fun observeLive(source: PlaybackKey) {
        live = source
    }

    fun retainOnly(source: PlaybackKey) {
        if (live != source) live = null
    }

    fun startPosition(source: PlaybackKey, parentId: String, resumeMs: Long?): Long? =
        if (parentId.startsWith(LIVE_PREFIX) || live == source) 0L else resumeMs
}

/** Compare two readings in the same single-period live timeline, even if its window slid. */
internal fun PlayerPlaybackSnapshot.progressSince(before: PlayerPlaybackSnapshot): Long {
    val delta = positionMs - before.positionMs
    if (!isLive || !before.isLive) return delta
    val offset = liveWindowOffsetMs ?: return delta
    val start = before.liveWindowOffsetMs ?: return delta
    return delta + (offset - start)
}
