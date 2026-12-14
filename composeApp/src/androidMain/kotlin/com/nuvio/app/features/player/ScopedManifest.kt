@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.RangedUri
import okhttp3.HttpUrl
import java.util.Locale

/** All addresses passed to libavformat must be session capabilities, including nested playlists. */
internal class ScopedManifest(private val child: (String, String, Int?) -> String) {
    private val uri = Regex("""([,:]URI=")([^"]+)(")""")
    private val extensions = setOf("m4s", "mp4", "m4a", "ts", "aac", "vtt", "webvtt", "ac3", "webm", "mp3", "m3u8")

    fun hls(text: String): String {
        var variant = false
        return text.lineSequence().joinToString("\n") { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> ""
                !line.startsWith('#') -> {
                    val suffix = line.substringBefore('?').substringAfterLast('.').lowercase()
                    val ext = if (variant) "m3u8" else suffix.takeIf { it in extensions } ?: "ts"
                    variant = false
                    child(line, ext, null)
                }
                else -> {
                    require(!line.startsWith("#EXT-X-DEFINE") && !line.startsWith("#EXT-X-CONTENT-STEERING"))
                    if (line.startsWith("#EXT-X-STREAM-INF:")) variant = true
                    val tag = line.substringBefore(':')
                    val kind = when (tag) {
                        "#EXT-X-MAP" -> "mp4"
                        "#EXT-X-KEY", "#EXT-X-SESSION-KEY" -> {
                            require(("METHOD=AES-128" in line || "METHOD=NONE" in line) &&
                                ("KEYFORMAT=" !in line || "KEYFORMAT=\"identity\"" in line))
                            "key"
                        }
                        "#EXT-X-PART", "#EXT-X-PRELOAD-HINT" -> "m4s"
                        else -> "m3u8"
                    }
                    require(!uri.replace(line, "").contains("URI", ignoreCase = true))
                    uri.replace(line) { m ->
                        m.groupValues[1] + child(m.groupValues[2], kind, null) + "\""
                    }
                }
            }
        } + "\n"
    }

    /**
     * Use Media3 for DASH addressing. Expose clear, single-period, indexed fMP4 as
     * local HLS renditions. Never let the native client expand arbitrary URL templates.
     * Each rendition reload fetches its MPD again, including the current live window.
     */
    fun dash(text: String, finalUrl: HttpUrl, rendition: Int?): String {
        require(!text.contains("<!", true) && !text.contains("ContentProtection", true))
        // Bound expansion before DashManifestParser materializes SegmentTimeline.
        val parser = android.util.Xml.newPullParser()
        parser.setInput(text.reader())
        var budget = 4096
        while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "S") {
                val repeat = parser.getAttributeValue(null, "r")?.toInt() ?: 0
                require(repeat in 0 until budget)
                budget -= repeat + 1
            }
        }
        val manifest = DashManifestParser().parse(Uri.parse(finalUrl.toString()), text.byteInputStream())
        require(manifest.periodCount == 1)
        val sets = manifest.getPeriod(0).adaptationSets
        require(sets.all { it.type == C.TRACK_TYPE_AUDIO || it.type == C.TRACK_TYPE_VIDEO })
        val streams = sets.flatMap { set -> set.representations.map { set.type to it } }
        require(streams.size in 1..32 && streams.all { it.second.format.drmInitData == null &&
            it.second.format.containerMimeType?.endsWith("/mp4") == true && it.second.initializationUri != null })
        if (rendition == null) return buildString {
            appendLine("#EXTM3U")
            val audio = streams.indices.filter { streams[it].first == C.TRACK_TYPE_AUDIO }
            val video = streams.indices.filter { streams[it].first == C.TRACK_TYPE_VIDEO }
            require(video.isNotEmpty())
            audio.forEachIndexed { n, i ->
                val language = streams[i].second.format.language?.takeIf { it.matches(Regex("[A-Za-z-]{2,16}")) } ?: "und"
                val url = child(finalUrl.toString(), "m3u8", i)
                appendLine("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Audio $i\",LANGUAGE=\"$language\",DEFAULT=${if (n == 0) "YES" else "NO"},URI=\"$url\"")
            }
            for (i in video) {
                val format = streams[i].second.format
                val group = if (audio.isEmpty()) "" else ",AUDIO=\"a\""
                appendLine("#EXT-X-STREAM-INF:BANDWIDTH=${format.bitrate.coerceAtLeast(1)},RESOLUTION=${format.width}x${format.height}$group")
                appendLine(child(finalUrl.toString(), "m3u8", i))
            }
        }
        val rep = streams[rendition].second
        val index = requireNotNull(rep.index)
        val base = rep.baseUrls.first().url
        val duration = manifest.getPeriodDurationUs(0)
        val now = System.currentTimeMillis() * 1000
        val first = index.getFirstAvailableSegmentNum(duration, now)
        val count = index.getAvailableSegmentCount(duration, now)
        require(count in 1L..4096L)
        val range = first until first + count
        val max = range.maxOf { index.getDurationUs(it, duration) }
        require(max > 0)
        fun address(uri: RangedUri, ext: String) = child(uri.resolveUriString(base), ext, null)
        return buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:7")
            appendLine("#EXT-X-TARGETDURATION:${(max + 999999) / 1000000}")
            appendLine("#EXT-X-MEDIA-SEQUENCE:$first")
            val init = requireNotNull(rep.initializationUri)
            val bytes = if (init.length > 0) ",BYTERANGE=\"${init.length}@${init.start}\"" else ""
            appendLine("#EXT-X-MAP:URI=\"${address(init, "mp4")}\"$bytes")
            for (number in range) {
                val segment = index.getSegmentUrl(number)
                val seconds = index.getDurationUs(number, duration) / 1000000.0
                appendLine(String.format(Locale.US, "#EXTINF:%.6f,", seconds))
                if (segment.length > 0) appendLine("#EXT-X-BYTERANGE:${segment.length}@${segment.start}")
                appendLine(address(segment, "m4s"))
            }
            if (!manifest.dynamic) appendLine("#EXT-X-ENDLIST")
        }
    }
}
