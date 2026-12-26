@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.os.SystemClock
import androidx.media3.common.util.UriUtil
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import okio.ByteString.Companion.encodeUtf8

internal fun ExoPlayer.livePlaylist(): HlsMediaPlaylist? =
    (currentManifest as? HlsManifest)?.mediaPlaylist?.takeIf {
        isCurrentMediaItemLive && isCurrentMediaItemDynamic && !it.hasEndTag &&
            it.segments.size in 1..512 && it.trailingParts.isEmpty()
    }

internal fun HlsMediaPlaylist.continuitySegments(): List<LiveSegment> {
    val result = ArrayList<LiveSegment>(segments.size)
    for (segment in segments) {
        if (segment.hasGapTag || segment.drmInitData != null || segment.fullSegmentEncryptionKeyUri != null ||
            segment.initializationSegment != null || segment.durationUs < 1000) return emptyList()
        val uri = UriUtil.resolve(baseUri, segment.url)
        val key = "$uri|${segment.byteRangeOffset}|${segment.byteRangeLength}"
        result += LiveSegment(key.encodeUtf8().sha256().hex(), segment.relativeStartTimeUs / 1000,
            segment.durationUs / 1000, discontinuitySequence + segment.relativeDiscontinuitySequence)
    }
    return result
}

internal fun ExoPlayer.captureHandoff(manual: Boolean): LiveHandoff? {
    val playlist = livePlaylist() ?: return null
    val clips = playlist.continuitySegments()
    val pos = currentPosition
    val i = clips.indexOfFirst { pos in it.start until it.start + it.duration }
    val anchor = clips.getOrNull(i)
    val before = if (i >= 2 && clips[i-2].discontinuity == anchor?.discontinuity)
        listOf(clips[i-2], clips[i-1]) else emptyList()
    return LiveHandoff(SystemClock.elapsedRealtime(), duration - pos, manual,
        anchor, pos - (anchor?.start ?: pos), before)
}
