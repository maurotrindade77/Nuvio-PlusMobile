@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.os.SystemClock
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.app.core.network.AppDns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Main thread only. Preflight never prepares media or replaces the active source. */
internal class LivePlaylistRecovery(
    private val player: ExoPlayer,
    private val actions: LiveManifestActions?,
    private val trace: LivePlaybackTrace.Handle,
    private val retryAfter: MediaRetryAfter,
    private val current: () -> Boolean,
) {
    private class Pending(
        val error: InvalidResponseCodeException,
        val network: Long,
        val finalUri: String,
        val playlistUri: String,
        val sequence: Long,
        val size: Int,
    ) {
        var expiry: Job? = null
        var job: Job? = null
        var started = false
        var choices: LiveChoices? = null
        var receivedAt = 0L
    }

    private var pending: Pending? = null
    var manual = false
        private set
    fun capture() = player.captureHandoff(manual)
    private var restoring: Long? = null

    fun restore(target: Long, delayed: Boolean) {
        manual = delayed
        restoring = target
        player.seekTo(target)
    }

    fun seek(position: Long) {
        val internal = restoring == position
        restoring = null
        if (internal) return
        val timeline = player.currentTimeline
        val index = player.currentMediaItemIndex
        val live = if (index in 0 until timeline.windowCount) {
            timeline.getWindow(index, androidx.media3.common.Timeline.Window()).defaultPositionMs
        } else 0L
        manual = live > 0L && position < live - 1_000L
        interrupt()
    }
    private var command = 0L
    private val network get() = AppDns.networkChanges.value

    fun discard() {
        pending?.let {
            pending = null
            it.expiry?.cancel()
            it.job?.cancel()
            trace.event(LiveTraceEvent.LookupDiscarded)
        }
    }

    fun interrupt(manualDelay: Boolean = false) {
        command++
        manual = manual || manualDelay
        discard()
        actions?.session?.plan?.invalidate()
    }

    fun playlistLoaded(uri: String, finalUri: String) {
        val group = pending ?: return
        if (group.error.dataSpec.uri.toString() == uri || group.finalUri == finalUri) discard()
    }

    fun timelineChanged(playlist: androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist?) {
        val group = pending ?: return
        if (playlist == null || playlist.baseUri != group.playlistUri ||
            playlist.mediaSequence != group.sequence || playlist.segments.size != group.size) discard()
    }

    private fun valid(generation: Long) = !manual && current() && actions?.current?.invoke() == true &&
        network == generation && AppDns.internetValidated.value && player.playWhenReady

    fun schedule(scope: CoroutineScope, error: InvalidResponseCodeException, finalUri: String, ahead: Long) {
        val callback = actions ?: return
        if (pending != null || !valid(network) || !player.isPlaying ||
            callback.session.tracking || error.responseCode != 404 ||
            error.headerFields.keys.any { it.equals("Retry-After", true) }) return
        val playlist = player.livePlaylist() ?: return
        val url = error.dataSpec.uri.toString()
        if (playlist.hasEndTag || (url != playlist.baseUri && finalUri != playlist.baseUri &&
                url != player.currentMediaItem?.localConfiguration?.uri.toString())) return
        val wait = lookupDelayMs(ahead) ?: return
        val request = Pending(error, network, finalUri, playlist.baseUri, playlist.mediaSequence, playlist.segments.size)
        pending = request
        trace.event(LiveTraceEvent.LookupScheduled, detail = wait.toInt(), aheadMs = ahead)
        request.job = scope.launch {
            try {
                delay(wait)
                if (!valid(request.network) || !player.isPlaying || player.totalBufferedDuration < 1000L) return@launch
                val choices = withTimeoutOrNull(12_000L) {
                    callback.prepare {
                        request.started = true
                        trace.event(LiveTraceEvent.LookupStarted, aheadMs = player.totalBufferedDuration)
                    }
                } ?: return@launch
                if (pending !== request || !valid(request.network)) return@launch
                request.choices = choices
                request.receivedAt = SystemClock.elapsedRealtime()
                trace.event(LiveTraceEvent.LookupReady)
                request.expiry = scope.launch {
                    delay(15_000L)
                    if (pending === request) discard()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (wait: com.nuvio.app.features.addons.AddonDeferred) {
                if (pending === request && valid(request.network)) {
                    retryAfter.deferFor(wait.waitMs)
                    trace.event(LiveTraceEvent.LookupDeferred, code = wait.status)
                }
            } catch (_: Exception) {
                // Failed lookup never interrupts healthy playback. The ordinary reopen remains available.
            } finally {
                if (request.choices == null && pending === request) discard()
            }
        }
    }

    /** Called only after an actual player failure. Reuse the same in-flight request, never launch another. */
    suspend fun recover(error: InvalidResponseCodeException, kind: LiveResource?, entry: String): Boolean {
        val callback = actions ?: return false
        val plan = callback.session.plan
        val generation = network
        if (error.responseCode != 404 || !valid(generation) ||
            error.headerFields.keys.any { it.equals("Retry-After", true) }) {
            interrupt()
            return false
        }
        if (plan.awaitingSecondFailure &&
            (kind == LiveResource.Manifest || (kind == null && entry == error.dataSpec.uri.toString()))) {
            val serial = command
            delay(5_000L)
            if (serial != command || !valid(generation) || player.playerError == null || callback.session.remainingMs == 0L) return false
            val item = plan.second(SystemClock.elapsedRealtime(), generation) ?: return false
            if (!callback.applyChoice(item)) return false
            trace.event(LiveTraceEvent.LiveFallback)
            return true
        }
        val stage = pending ?: return false
        if ((kind != null && kind != LiveResource.Manifest) || stage.error !== error || !stage.started || stage.network != generation) {
            discard()
            return false
        }
        stage.job?.join()
        if (pending !== stage || !valid(generation) || player.playerError == null) return false
        pending = null
        stage.expiry?.cancel()
        val choices = stage.choices ?: return false
        val match = plan.first(choices, stage.receivedAt, SystemClock.elapsedRealtime(), generation) ?: return false
        if (!callback.applyChoice(match)) return false
        callback.session.next()
        trace.event(LiveTraceEvent.LookupUsed)
        return true
    }
}
