package com.nuvio.app.features.player

import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream

/**
 * One factory per media item. Inspect the bytes the HLS loader actually requested.
 * A healthy playlist never consumes a single-use segment in a speculative Range GET.
 * Keep only the first TS initialization data per rendition, never a response or player.
 */
internal class VodParameterSets {
    private val lists = LinkedHashMap<String, Rendition>()

    @Synchronized fun register(base: String, body: String): Boolean {
        val previous = lists.remove(base)
        if (!base.isWeb() || "#EXT-X-GAP" in body || "#EXT-X-PART:" in body) return true
        val names = HlsParameterSetInit.eligibleSegmentUris(body) ?: return true
        // Retain the old bounded check for oversized/ambiguous lists instead of
        // keeping an unbounded secondary index or crossing rendition boundaries.
        val maxChars = 512 * 1024
        if (names.size > 4096 || body.length > maxChars || lists.size >= 8) return false
        var left = maxChars - lists.entries.sumOf { it.key.length + it.value.chars } - base.length
        val urls = LinkedHashSet<String>()
        for (name in names) {
            val url = UriUtil.resolve(base, name)
            if (!url.isWeb()) return true
            left -= url.length
            if (left < 0 || !urls.add(url)) return false
        }
        lists[base] = previous?.takeIf { it.keys.toList() == urls.toList() } ?: Rendition(urls)
        return true
    }

    private fun String.isWeb() = startsWith("https://", true) || startsWith("http://", true)

    @Synchronized fun resolve(spec: DataSpec): Segment? {
        if (lists.isEmpty() || spec.length != -1L || spec.flags != 0 || spec.httpMethod != DataSpec.HTTP_METHOD_GET) return null
        val url = spec.uri.toString()
        val list = lists.values.singleOrNull { url in it.keys } ?: return null
        return Segment(list, url)
    }

    class Rendition(val keys: LinkedHashSet<String>) {
        val first = keys.first()
        val second = keys.elementAt(1)
        val chars = keys.sumOf { it.length }
        private var checked = false
        @Volatile var healthy = false
        @Volatile var init: Init? = null
        val assisted = HashSet<String>()

        @Synchronized fun claimFirst(): Boolean {
            if (checked || init != null) return false
            checked = true
            return true
        }

        @Synchronized fun remember(head: HlsParameterSetInit.SegmentHead) {
            if (init != null || !head.hasParameterSets) return
            val bytes = HlsParameterSetInit.buildInitSegment(head) ?: return
            init = Init(head.videoPid, bytes)
        }
    }

    class Init(val pid: Int, val bytes: ByteArray)
    class Segment(private val list: Rendition, private val url: String) {
        // Report virtual offsets only to Media3. A retry must request physical
        // bytes from the CDN, excluding any locally prepended PAT/PMT/SPS/PPS.
        fun resumePrefix(): ByteArray? = synchronized(list) {
            if (url in list.assisted) list.init?.bytes else null
        }

        var prefixSize = 0
            private set

        fun inspect(read: (ByteArray, Int, Int) -> Int, fetch: (String) -> ByteArray?): ByteArray? {
            synchronized(list) { list.assisted.remove(url) }
            if (list.healthy) return null
            val head = ByteArrayOutputStream()
            val block = ByteArray(4096)
            while (head.size() < HlsParameterSetInit.SEGMENT_HEAD_BYTES) {
                val n = read(block, 0, minOf(block.size, HlsParameterSetInit.SEGMENT_HEAD_BYTES - head.size()))
                if (n <= 0) break
                head.write(block, 0, n)
                if (HlsParameterSetInit.isSegmentHeadConclusive(head.toByteArray())) break
            }
            val bytes = head.toByteArray()
            val info = HlsParameterSetInit.scanSegmentHead(bytes)
            if (url == list.first) {
                if (info != null && info.hasParameterSets) list.remember(info)
                return bytes
            }
            if (info == null || !info.reachedFirstSlice || info.hasParameterSets) {
                if (url == list.second && info?.hasParameterSets == true) list.healthy = true
                return bytes
            }
            // A first open in the middle (resume/seek) is the only case where
            // the initial segment may not have been observed by this factory.
            if (list.claimFirst()) fetch(list.first)?.let(HlsParameterSetInit::scanSegmentHead)?.let(list::remember)
            val init = list.init?.takeIf { it.pid == info.videoPid } ?: return bytes
            synchronized(list) { list.assisted.add(url) }
            prefixSize = init.bytes.size
            return init.bytes + bytes
        }
    }
}
