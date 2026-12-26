package com.nuvio.app.features.player

/** One-shot position evidence, never an absolute offset carried across unrelated playlists. */
internal data class LiveSegment(val id: String, val start: Long, val duration: Long, val discontinuity: Int)

internal class LiveHandoff(
    val capturedAt: Long,
    val lag: Long,
    val manual: Boolean,
    val anchor: LiveSegment?,
    val within: Long,
    val previous: List<LiveSegment>,
) {
    fun target(now: Long, segments: List<LiveSegment>, duration: Long): Long? {
        if (now - capturedAt !in 0L..12_000L || duration < 2_000L) return null
        fun LiveSegment.matches(other: LiveSegment) =
            id == other.id && this.duration == other.duration && discontinuity == other.discontinuity
        val exact = anchor?.let { source -> segments.singleOrNull { it.matches(source) } }
        if (exact != null && within in 0L until exact.duration) {
            return (exact.start + within).takeIf { it in 0L until duration }
        }
        // A pair of preceding segments can identify a boundary across different cuts.
        if (previous.size == 2 && anchor != null && segments.none { it.id == anchor.id }) {
            val i = (2 until segments.size).singleOrNull { i ->
                segments[i-2].matches(previous[0]) && segments[i-1].matches(previous[1]) &&
                    segments[i].discontinuity == anchor.discontinuity &&
                    segments[i-1].start + segments[i-1].duration == segments[i].start
            }
            if (i != null) return segments[i].start
        }
        return (duration - lag).takeIf { manual && lag > 0 && it in 0L until duration }
    }
}
