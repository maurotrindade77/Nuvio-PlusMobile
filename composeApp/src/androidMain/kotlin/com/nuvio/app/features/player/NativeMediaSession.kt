package com.nuvio.app.features.player

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import androidx.compose.runtime.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.platform.LocalContext
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal val LocalPlaybackProbe = staticCompositionLocalOf<((AndroidPlaybackEngine, PlayerPlaybackSnapshot) -> Unit)?> { null }

internal fun Context.hasPlaybackGrant(url: String) =
    checkUriPermission(Uri.parse(url), Process.myPid(), Process.myUid(),
        Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

internal data class NativeMediaSession(
    val video: String,
    val audio: String?,
    val tracks: List<StreamSubtitle>,
    val transport: MpvSessionTransport?,
    val trace: PlaybackTraceHandle,
)

@Composable
internal fun rememberNativeMediaSession(
    url: String, audio: String?, headers: Map<String, String>, tracks: List<StreamSubtitle>,
    onError: (String?) -> Unit,
): NativeMediaSession? {
    val context = LocalContext.current
    val policy = PlaybackHttpPolicy.state.collectAsState().value
    val channel = LocalLivePlaybackChannel.current
    val torrent = LocalOwnedTorrent.current
    val error by rememberUpdatedState(onError)
    val key = listOf(url, audio, headers, tracks, policy, torrent, channel?.usage)
    var session by remember(key) { mutableStateOf<NativeMediaSession?>(null) }
    val consent = remember(key) { CompletableDeferred<Boolean>() }
    var pending by remember(key) { mutableStateOf(false) }
    if (pending) {
        fun decide(value: Boolean) {
            pending = false
            consent.complete(value)
        }
        AlertDialog(
            onDismissRequest = { decide(false) },
            title = { Text(stringResource(Res.string.playback_http_title)) },
            text = { Text(stringResource(Res.string.playback_http_prompt)) },
            confirmButton = {
                TextButton(onClick = { decide(true) }) { Text(stringResource(Res.string.playback_http_once)) }
            },
            dismissButton = {
                TextButton(onClick = { decide(false) }) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
    }
    val trace = remember(key) { PlaybackTraceHandle() }
    LaunchedEffect(key) {
        // A Media3 playlist position is never valid as a seek in MPV.
        trace.start("libmpv", channel, url)
        channel?.pending?.let {
            (channel.journal as? PlaybackLogRecorder)?.switched(it, SceneBasis.ENGINE, null, null)
            channel.finishSwitch(it, verified = false)
        }
        val scope = PlaybackHttpScope(policy).apply { usage = channel?.usage }
        var bridge: MpvSessionTransport? = null
        var descriptor: android.os.ParcelFileDescriptor? = null
        try {
            session = withContext(Dispatchers.IO) {
                val origin = url.toHttpUrlOrNull()
                val client by lazy { PlayerPlaybackNetworking.sessionClient(scope, trace) }
                fun resource(target: String, fields: Map<String, String>, shared: Boolean): String {
                    if (!remoteMedia(target)) {
                        require(!target.startsWith("http", true) || target == url && isEngineLoopback(url) &&
                            (torrent || com.nuvio.app.features.usenet.UsenetPlayback.isEngineUrl(url)))
                        return target
                    }
                    val transport = bridge ?: MpvSessionTransport(scope, client, ask = {
                        runBlocking {
                            withContext(Dispatchers.Main) { if (!consent.isCompleted && scope.canAsk) pending = true }
                            consent.await()
                        }
                    }, incompatible = {
                        trace.detail(PlaybackTraceEvent.ERROR, "MPV • manifesto incompatível • use ExoPlayer")
                    }).also { bridge = it }
                    return transport.register(target, fields, origin.takeIf { shared }, playbackRoot = shared)
                }
                val video = if (url.startsWith("content://")) {
                    check(context.hasPlaybackGrant(url))
                    val file = checkNotNull(context.contentResolver.openFileDescriptor(Uri.parse(url), "r"))
                    descriptor = file
                    "fd://${file.fd}"
                } else resource(url, headers, true)
                val sound = audio?.takeIf { it.isNotBlank() }?.let { resource(it, headers, true) }
                val subtitles = tracks.mapNotNull { item ->
                    if (item.url.startsWith("http", true) && !remoteMedia(item.url)) null
                    else item.copy(url = resource(item.url, item.headers.orEmpty(), false), headers = null)
                }
                NativeMediaSession(video, sound, subtitles, bridge, trace)
            }
            awaitCancellation()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            trace.detail(PlaybackTraceEvent.ERROR, "MPV • acesso à fonte indisponível")
            error("Acesso à fonte indisponível. Selecione o arquivo novamente ou use ExoPlayer.")
        } finally {
            consent.complete(false)
            scope.close()
            withContext(NonCancellable + Dispatchers.IO) {
                bridge?.close()
                descriptor?.close()
            }
            trace.finish()
        }
    }
    return session
}
