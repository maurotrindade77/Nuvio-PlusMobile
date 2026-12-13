@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.nuvio.app.core.auth.findCause

@kotlinx.serialization.Serializable
internal enum class LiveResource { Manifest, Segment, Audio, Subtitle, Key, Other }

/** Player-local correlation. Never persist the request, its URI, headers or exception. */
internal class LiveLoadTracker {
    private data class Request(val uri: android.net.Uri, val method: Int, val position: Long, val length: Long)
    private fun DataSpec.request() = Request(uri, httpMethod, position, length)
    private data class Failure(val request: Request, val status: Int, val kind: LiveResource, val time: Long, val count: Int)
    private val failures = linkedMapOf<Long, Failure>()
    private val active = mutableSetOf<Long>()
    private var newestTask = -1L
    private var retiredThrough = -1L
    var firstFrame = false
        private set
    var established = false
        private set

    fun rendered() { firstFrame = true }

    fun observe(live: Boolean, ready: Boolean) {
        if (firstFrame && live && ready) established = true
    }

    fun beginAttempt() {
        failures.clear()
        active.clear()
        retiredThrough = newestTask
        firstFrame = false
        established = false
    }

    fun started(id: Long) {
        if (id <= retiredThrough) return
        newestTask = maxOf(newestTask, id)
        active.add(id)
        if (active.size > 128) active.remove(active.first())
    }

    // A fatal playlist error can cancel the loader before onPlayerError is dispatched.
    fun canceled(id: Long) { active.remove(id) }

    fun completed(id: Long) {
        active.remove(id)
        failures.remove(id)
    }

    fun failed(info: LoadEventInfo, data: MediaLoadData, cause: Throwable): LiveResource {
        val resource = when {
            data.trackType == C.TRACK_TYPE_TEXT || info.dataSpec.uri.withoutSubtitleMarker() != null ||
                data.trackFormat?.sampleMimeType?.let { MimeTypes.isText(it) } == true -> LiveResource.Subtitle
            data.dataType == C.DATA_TYPE_MANIFEST -> LiveResource.Manifest
            data.dataType == C.DATA_TYPE_DRM -> LiveResource.Key
            data.trackType == C.TRACK_TYPE_AUDIO -> LiveResource.Audio
            data.dataType == C.DATA_TYPE_MEDIA -> LiveResource.Segment
            else -> LiveResource.Other
        }
        val http = cause.findCause<InvalidResponseCodeException>()
        val id = info.loadTaskId
        if (id !in active) return resource
        val previous = failures.remove(id)
        if (http != null && (http.responseCode == 404 || http.responseCode == 410)) {
            failures[id] = Failure(http.dataSpec.request(), http.responseCode, resource, info.elapsedRealtimeMs,
                (previous?.count ?: 0) + 1)
            if (failures.size > 32) failures.remove(failures.keys.first())
        }
        return resource
    }

    // Some dynamic MPDs keep retrying without a terminal callback. Wait for both
    // repeated failures of the same task and actual starvation of the player.
    fun stalledMpd(now: Long, ahead: Long): Int? {
        if (!established || ahead > 500L) return null
        val entry = failures.entries.lastOrNull { it.key in active && it.value.kind == LiveResource.Manifest }
            ?: return null
        return entry.value.takeIf { it.count >= 4 && now - it.time in 0..8_000L }?.status
    }

    fun match(http: InvalidResponseCodeException, now: Long): LiveResource? {
        val request = http.dataSpec.request()
        return failures.values.filter {
            it.request == request && it.status == http.responseCode && now - it.time in 0..45_000L
        }.map { it.kind }.distinct().singleOrNull()
    }
}
