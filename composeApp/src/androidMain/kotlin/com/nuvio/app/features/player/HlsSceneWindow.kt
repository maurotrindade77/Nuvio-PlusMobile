@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import java.security.MessageDigest
import okio.ByteString.Companion.encodeUtf8

// Adapted from the C38 HlsLiveOverlap and sharedByteWindow. This observer has no
// HTTP client, read-ahead or startup gate. Only complete, naturally read TS parts count.
private const val PACKET = 188L
private const val PART_LIMIT = 2L * 1024 * 1024
private const val GROUP_LIMIT = 8
private fun key(uri: String) = uri.encodeUtf8().sha256().hex()
private fun HlsMediaPlaylist.continuous() = !hasEndTag && protectionSchemes == null &&
    targetDurationUs in 1..60_000_000L && segments.size in 3..256 && trailingParts.isEmpty() &&
    segments.all { !it.hasGapTag && it.relativeDiscontinuitySequence == 0 &&
        it.durationUs in 1..60_000_000L && it.parts.isEmpty() && it.initializationSegment == null &&
        it.drmInitData == null && it.fullSegmentEncryptionKeyUri == null }

internal class HlsSceneWindow {
    internal data class Id(val uri: String, val sequence: Long, val disc: Int, val duration: Long)
    internal data class Part(val id: Id, val size: Long, val hash: ByteArray)
    internal data class Group(val pieces: List<Part>, val duration: Long, val offset: Long)
    internal data class Ranges(val file: String, val boundaries: Map<Long, Long>)
    internal data class Match(val segment: Id, val offset: Long)

    /** Only opaque keys, positions and digests cross a player change. */
    internal class Evidence(
        val disc: Int, val atProgramTime: Long?, val positionUs: Long,
        val groups: List<Group>, val ranges: Ranges?,
    ) : LiveSceneEvidence {
        fun target(next: HlsMediaPlaylist, match: Match?): Long? {
            if (!next.continuous() || next.discontinuitySequence != disc) return null
            val mapped = if (ranges != null) {
                val other = ranges(next) ?: return null
                if (ranges.file != other.file) return null
                val common = ranges.boundaries.filterKeys { it in other.boundaries }
                if (common.size < 3 || common.values.none { it <= positionUs } ||
                    common.values.none { it > positionUs }) return null
                val delta = common.map { (offset, time) -> other.boundaries.getValue(offset) - time }
                    .distinct().singleOrNull() ?: return null
                positionUs + delta
            } else {
                if (match == null) return null
                val index = ids(next).indexOf(match.segment)
                if (index < 0) return null
                next.segments[index].relativeStartTimeUs + match.offset
            }
            if (mapped < 0 || next.durationUs - mapped < 2 * next.targetDurationUs + 1_500_000L) return null
            if (atProgramTime != null && next.hasProgramDateTime &&
                kotlin.math.abs(atProgramTime - (next.startTimeUs + mapped)) > 1000L) return null
            return mapped / 1000L
        }
    }

    private val parts = ArrayDeque<Part>()
    @Volatile private var current = emptyMap<String, Id>()
    @Volatile private var evidence: Evidence? = null
    @Volatile private var match: Match? = null
    @Volatile private var ambiguous = false
    @Volatile var onMatch: (() -> Unit)? = null

    fun timeline(timeline: Timeline) {
        if (timeline.windowCount != 1) return
        val manifest = timeline.getWindow(0, Timeline.Window()).manifest as? HlsManifest ?: return
        applied(manifest.mediaPlaylist)
    }

    fun applied(p: HlsMediaPlaylist?) {
        current = if (p != null && p.continuous()) ids(p).associateBy { it.uri } else emptyMap()
    }

    @Synchronized fun expect(next: Evidence?) {
        evidence = next
        ambiguous = false
        match = null
        if (next == null) onMatch = null
    }

    @Synchronized fun verified(p: HlsMediaPlaylist): Long? =
        if (ambiguous) null else evidence?.target(p, match)

    @Synchronized fun capture(p: HlsMediaPlaylist, positionMs: Long): Evidence? {
        if (!p.continuous() || positionMs !in 0 until p.durationUs / 1000) return null
        val at = positionMs * 1000
        val stamp = if (p.hasProgramDateTime) p.startTimeUs + at else null
        ranges(p)?.let { return Evidence(p.discontinuitySequence, stamp, at, emptyList(), it) }
        val ids = ids(p)
        if (ids.isEmpty()) return null
        val index = p.segments.indexOfLast { it.relativeStartTimeUs <= at }
        val known = parts.associateBy { it.id }
        val center = known[ids.getOrNull(index)] ?: return null
        if (parts.count { it.hash.contentEquals(center.hash) } != 1) return null
        val groups = mutableListOf<Group>()
        // No missing prefix inference on Mobile. The group must straddle the selected scene.
        for (start in maxOf(0, index - GROUP_LIMIT + 2) until index) {
            val group = mutableListOf<Part>()
            var duration = 0L
            for (end in start until minOf(start + GROUP_LIMIT, ids.size)) {
                val part = known[ids[end]] ?: break
                group.add(part)
                duration += part.id.duration
                val within = at - p.segments[start].relativeStartTimeUs
                if (end > index && duration - within >= 3_000_000L)
                    groups += Group(group.toList(), duration, within)
            }
        }
        return if (groups.isEmpty()) null else Evidence(p.discontinuitySequence, stamp, at, groups, null)
    }

    internal fun reader(uri: String, size: Long): Reader? {
        if (current.isEmpty() || size !in PACKET..(GROUP_LIMIT * PART_LIMIT) || size % PACKET != 0L) return null
        val id = current[key(uri)] ?: return null
        val incoming = evidence
        val group = incoming?.groups?.singleOrNull { group ->
            group.duration == id.duration && group.pieces.sumOf { it.size } == size
        }
        if (group == null && size > PART_LIMIT) return null
        return Reader(size, group) { digest, verified ->
            val notify = synchronized(this) {
                if (size <= PART_LIMIT) {
                    parts.removeAll { it.id == id }
                    if (parts.size == 24) parts.removeFirst()
                    parts.addLast(Part(id, size, digest))
                }
                if (incoming === evidence && verified && group != null) {
                    val found = Match(id, group.offset)
                    if (match != null && match != found) ambiguous = true
                    match = found
                    onMatch
                } else null
            }
            notify?.invoke()
        }
    }

    internal class Reader(
        private val size: Long, private val group: Group?, private val complete: (ByteArray, Boolean) -> Unit,
    ) {
        private val digest = MessageDigest.getInstance("SHA-256")
        private val piece = group?.let { MessageDigest.getInstance("SHA-256") }
        private var read = 0L
        private var index = 0
        private var boundary = group?.pieces?.first()?.size ?: size
        private var good = true
        private var matches = group != null

        fun accept(bytes: ByteArray, offset: Int, count: Int) {
            if (!good || count <= 0) return
            if (count > size - read) { good = false; return }
            var pos = offset
            val end = pos + count
            var sync = pos + ((PACKET - read % PACKET) % PACKET).toInt()
            while (sync < end) {
                if (bytes[sync] != 0x47.toByte()) { good = false; return }
                sync += PACKET.toInt()
            }
            digest.update(bytes, offset, count)
            while (pos < end) {
                val n = minOf(end - pos, (boundary - read).toInt())
                piece?.update(bytes, pos, n)
                pos += n
                read += n
                if (read == boundary && group != null) {
                    if (!piece!!.digest().contentEquals(group.pieces[index].hash)) matches = false
                    index++
                    if (index < group.pieces.size) boundary += group.pieces[index].size
                }
            }
        }

        fun finish() {
            if (good && read == size) complete(digest.digest(), matches)
            good = false
        }
    }

    fun wrap(factory: DataSource.Factory) = DataSource.Factory {
        val upstream = factory.createDataSource()
        object : DataSource by upstream {
            private var active: Reader? = null
            override fun open(dataSpec: DataSpec): Long {
                active = null
                val length = upstream.open(dataSpec)
                if (dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()) {
                    active = reader(dataSpec.uri.toString(), length)
                }
                return length
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = upstream.read(buffer, offset, length)
                if (count > 0) active?.accept(buffer, offset, count)
                return count
            }

            override fun close() {
                val finished = active
                active = null
                upstream.close()
                finished?.finish()
            }
        }
    }

    companion object {
        private fun ids(p: HlsMediaPlaylist): List<Id> {
            if (p.segments.any { it.byteRangeLength != -1L }) return emptyList()
            val result = p.segments.mapIndexed { i, s ->
                Id(key(UriUtil.resolve(p.baseUri, s.url)), p.mediaSequence + i, p.discontinuitySequence, s.durationUs)
            }
            return if (result.distinctBy { it.uri }.size == result.size) result else emptyList()
        }

        private fun ranges(p: HlsMediaPlaylist): Ranges? {
            val first = p.segments.first()
            if (first.byteRangeLength <= 0) return null
            val file = UriUtil.resolve(p.baseUri, first.url)
            if (!file.startsWith("https://") || !file.substringBefore('?').endsWith(".ts", true)) return null
            var end = first.byteRangeOffset
            if (end < 0) return null
            val boundaries = mutableMapOf<Long, Long>()
            for (s in p.segments) {
                if (s.byteRangeOffset != end || s.byteRangeLength <= 0 || s.byteRangeLength % PACKET != 0L ||
                    s.byteRangeLength > Long.MAX_VALUE - end || UriUtil.resolve(p.baseUri, s.url) != file) return null
                boundaries[end] = s.relativeStartTimeUs
                end += s.byteRangeLength
            }
            boundaries[end] = p.durationUs
            return Ranges(key(file), boundaries)
        }
    }
}
