package com.nuvio.app.features.player

/** Only local evidence from loaded playlists. Never carry the old window clock across providers. */
internal data class LiveSegment(
    val id: String, val start: Long, val duration: Long, val discontinuity: Int,
    val whole: Boolean = true, val programTimeUs: Long? = null,
) {
    fun matches(other: LiveSegment) = id == other.id && duration == other.duration &&
        discontinuity == other.discontinuity &&
        (programTimeUs == null || other.programTimeUs == null || programTimeUs == other.programTimeUs)
}

internal interface LiveSceneEvidence

internal class LiveHandoff(
    val capturedAt: Long,
    val lag: Long,
    val manual: Boolean,
    private val anchor: LiveSegment?,
    private val within: Long,
    private val source: List<LiveSegment>,
    val followingLive: Boolean,
    val scene: LiveSceneEvidence? = null,
) {
    val requestedMs get() = anchor?.let { it.start + within }
    fun fresh(now: Long) = now - capturedAt in 0L..12_000L
    fun exactPosition(segments: List<LiveSegment>, duration: Long): Long? {
        val old = anchor ?: return null
        if (!old.whole || source.count { it.id == old.id } != 1) return null
        val exact = segments.singleOrNull { it.id == old.id } ?: return null
        if (!exact.whole || !exact.matches(old) || within !in 0 until exact.duration) return null
        return (exact.start + within).takeIf { it in 0 until duration }
    }

    private fun clear(clips: List<LiveSegment>) = clips.size in 3..256 &&
        clips.all { it.whole && it.duration in 1..60_000 && it.discontinuity == clips.first().discontinuity } &&
        clips.distinctBy { it.id }.size == clips.size &&
        clips.zipWithNext().all { (a, b) -> a.start + a.duration == b.start }

    fun target(now: Long, segments: List<LiveSegment>, duration: Long, defaultMs: Long, targetMs: Long): Long? {
        if (!fresh(now) || duration < 2_000L) return null
        exactPosition(segments, duration)?.let { return it }
        val delayed = (duration - lag).takeIf { lag > 0 && it in 0L until duration }
        // A deliberate pause or seek wins over any estimate based on a previous pair.
        if (manual) return delayed
        if (targetMs !in 1..60_000 || defaultMs !in 0 until duration || !clear(source) || !clear(segments)) return null
        fun safe(start: Long) = duration - start >= 2 * targetMs + 1_500L
        if (!followingLive) return delayed?.takeIf { it < defaultMs && safe(it) }
        val index = source.indexOf(anchor ?: return null)
        if (index < 2 || segments.any { it.id == anchor.id }) return null
        val previous = source[index - 1]
        val positions = segments.withIndex().associate { it.value.id to it.index }
        val j = positions[previous.id] ?: return null
        if (j < 1 || segments[j - 1].id != source[index - 2].id) return null
        val boundary = segments[j].start
        if (within + previous.duration > 9_000 || boundary <= defaultMs || !safe(boundary)) return null
        for (old in source) {
            val next = segments[positions[old.id] ?: continue]
            if (!old.matches(next) || old.start - previous.start != next.start - boundary) return null
        }
        // The cut after this segment is unknown. Resume at the last proven start.
        return boundary
    }
}
