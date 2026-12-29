package com.nuvio.app.features.addons

import co.touchlab.kermit.Logger
import com.nuvio.app.core.sync.ContentDiagnostics
import com.nuvio.app.features.servers.ServerItemRef
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

enum class AddonPlayerAction(val wireValue: String) {
    START("start"),
    PAUSE("pause"),
    STOP("stop"),
}

enum class AddonLibraryAction(val wireValue: String) {
    LIBRARY_ADD("libraryAdd"),
    LIBRARY_REMOVE("libraryRemove"),
    WATCHED("watched"),
    UNWATCHED("unwatched"),
}

data class AddonPlayerEventTarget(
    val type: String,
    val videoId: String,
)

private const val LIBRARY_EVENT_VIDEOS_COUNT = 100
private const val EVENT_TIMEOUT_MS = 10_000L

object AddonEventDispatcher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("AddonEvents")
    private val lock = SynchronizedObject()
    private val queues = mutableMapOf<Any, Channel<AddonDelivery>>()

    fun hasEnabledAddonFor(resource: String): Boolean =
        AddonRepository.uiState.value.addons.any { addon ->
            addon.isActive && addon.manifest?.resources?.any { it.name == resource } == true
        }

    fun player(
        target: AddonPlayerEventTarget,
        action: AddonPlayerAction,
        currentTimeMs: Long,
        durationMs: Long,
    ) {
        dispatch(
            resource = ADDON_PLAYER_RESOURCE,
            type = target.type,
            id = target.videoId,
            extra = listOf(
                "action" to action.wireValue,
                "currentTime" to currentTimeMs.coerceAtLeast(0L).toString(),
                "duration" to durationMs.coerceAtLeast(0L).toString(),
            ),
        )
    }

    fun library(
        type: String,
        id: String,
        action: AddonLibraryAction,
    ) {
        dispatch(
            resource = ADDON_LIBRARY_RESOURCE,
            type = type,
            id = id,
            extra = listOf("action" to action.wireValue),
        )
    }

    fun libraryVideos(
        type: String,
        id: String,
        action: AddonLibraryAction,
        videoIds: Collection<String>,
    ) {
        libraryVideoIdChunks(videoIds).forEach { chunk ->
            dispatch(
                resource = ADDON_LIBRARY_RESOURCE,
                type = type,
                id = id,
                extra = listOf(
                    "action" to action.wireValue,
                    "videoId" to chunk.joinToString(","),
                ),
            )
        }
    }

    private fun dispatch(
        resource: String,
        type: String,
        id: String,
        extra: List<Pair<String, String>>,
    ) {
        if (type.isBlank() || id.isBlank() || ServerItemRef.isServerId(id)) return
        val created = TimeSource.Monotonic.markNow()
        AddonRepository.uiState.value.addons.filter { it.isActive }.distinctBy { it.manifestUrl }.forEach { addon ->
            val manifest = addon.manifest ?: return@forEach
            if (!manifest.supportsResource(resource, type, id)) return@forEach
            val url = buildAddonEventUrl(manifest.transportUrl, resource, type, id, extra)
            val access = AddonAccess.capture(addon)
            synchronized(lock) {
                val queue = queues.getOrPut(access.permit) {
                    Channel<AddonDelivery>(128).also { channel ->
                        scope.launch { drain(access.permit, channel) }
                    }
                }
                if (!queue.trySend(AddonDelivery(access, created, url)).isSuccess) ContentDiagnostics.cancelled()
            }
        }
    }

    private suspend fun drain(permit: Any, queue: Channel<AddonDelivery>) {
        while (true) {
            val delivery = withTimeoutOrNull(30_000L) { queue.receive() } ?: synchronized(lock) {
                queue.tryReceive().getOrNull() ?: run { queues.remove(permit); return }
            }
            if (delivery.access.allowed() && delivery.created.elapsedNow().inWholeMilliseconds < EVENT_TIMEOUT_MS) {
                send(delivery)
            } else ContentDiagnostics.cancelled()
        }
    }

    private suspend fun send(delivery: AddonDelivery) {
        try {
            withTimeout(EVENT_TIMEOUT_MS) {
                withContext(delivery.access) { sendAddonEvent(delivery.url) }
            }
        } catch (error: TimeoutCancellationException) {
            log.w { "Add-on event timed out" }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log.w { "Add-on event failed" }
        }
    }
}

// Events are ordered side effects. Respect origin cooldowns without joining identical reads
// or replaying a stale action when a cooldown expires.
internal suspend fun sendAddonEvent(url: String) {
    readInstalledAddon(url, forceRefresh = true)
}

internal fun libraryVideoIdChunks(videoIds: Collection<String>): List<List<String>> =
    videoIds
        .filter(String::isNotBlank)
        .distinct()
        .chunked(LIBRARY_EVENT_VIDEOS_COUNT)

internal fun buildAddonEventUrl(
    manifestUrl: String,
    resource: String,
    type: String,
    id: String,
    extra: List<Pair<String, String>>,
): String =
    buildAddonResourceUrl(
        manifestUrl = manifestUrl,
        resource = resource,
        type = type,
        id = id,
        extraPathSegment = extra.joinToString("&") { (name, value) ->
            "${name.encodeAddonPathSegment()}=${value.encodeAddonPathSegment()}"
        },
    )

private class AddonDelivery(val access: AddonAccess, val created: TimeMark, val url: String)
