package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.player.LivePlaybackTrace
import com.nuvio.app.features.player.LiveTraceEvent
import com.nuvio.app.features.player.LiveTraceReport
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun LivePlaybackTraceSettings(isTablet: Boolean) {
    var show by remember { mutableStateOf(false) }
    SettingsNavigationRow(
        title = stringResource(Res.string.live_trace_title),
        description = stringResource(Res.string.live_trace_scope),
        isTablet = isTablet,
        onClick = { show = true },
    )
    if (show) {
        val profile by ProfileRepository.state.collectAsStateWithLifecycle()
        val report by produceState<LiveTraceReport?>(null, profile.activeProfile) {
            value = withContext(Dispatchers.IO) { LivePlaybackTrace.latest() }
        }
        AlertDialog(
            onDismissRequest = { show = false },
            title = { Text(stringResource(Res.string.live_trace_title)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    item { Text(stringResource(Res.string.live_trace_scope)) }
                    val current = report
                    if (current == null) {
                        item { Text(stringResource(Res.string.live_trace_empty)) }
                    } else {
                        item {
                            Text(
                                stringResource(Res.string.live_trace_summary, current.session, current.attempts),
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                        items(current.incidents) { incident ->
                            Text(stringResource(
                                Res.string.live_trace_incident,
                                incident.attempt, incident.offsetMs, stringResource(incident.kind.label()),
                            ))
                            incident.durationMs?.let { duration ->
                                val closedBy = incident.closedBy?.let { stringResource(it.label()) }.orEmpty()
                                Text(stringResource(Res.string.live_trace_duration, duration, closedBy))
                            }
                            if (incident.detail != null || incident.code != null) {
                                val unavailable = stringResource(Res.string.live_trace_unavailable)
                                Text(stringResource(
                                    Res.string.live_trace_detail,
                                    incident.detail?.toString() ?: unavailable,
                                    incident.code?.toString() ?: unavailable,
                                ))
                            }
                        }
                        items(current.samples) { sample ->
                            val unavailable = stringResource(Res.string.live_trace_unavailable)
                            Text(stringResource(
                                Res.string.live_trace_sample,
                                sample.attempt, sample.offsetMs, sample.positionMs, sample.bufferedAheadMs,
                            ))
                            Text(stringResource(
                                Res.string.live_trace_rendering,
                                stringResource(if (sample.playing) Res.string.live_trace_advancing else Res.string.live_trace_not_advancing),
                                sample.videoFrames?.toString() ?: unavailable,
                                sample.videoFramesDelta?.toString() ?: unavailable,
                                sample.sinceAudioAdvanceMs?.let { "$it ms" } ?: unavailable,
                            ), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { show = false }) { Text(stringResource(Res.string.action_close)) }
            },
        )
    }
}

private fun LiveTraceEvent.label() = when (this) {
    LiveTraceEvent.Attempt -> Res.string.live_trace_attempt
    LiveTraceEvent.Startup -> Res.string.live_trace_startup
    LiveTraceEvent.Playing -> Res.string.playback_trace_resume
    LiveTraceEvent.Pause -> Res.string.playback_trace_pause
    LiveTraceEvent.Rebuffer -> Res.string.live_trace_rebuffer
    LiveTraceEvent.Idle -> Res.string.live_trace_idle
    LiveTraceEvent.Ended -> Res.string.playback_trace_ended
    LiveTraceEvent.FirstFrame -> Res.string.playback_trace_first_frame
    LiveTraceEvent.LoadError -> Res.string.live_trace_load_error
    LiveTraceEvent.LoadCanceled -> Res.string.live_trace_load_canceled
    LiveTraceEvent.Error -> Res.string.playback_trace_error
    LiveTraceEvent.Tracks -> Res.string.live_trace_tracks
    LiveTraceEvent.AudioAdvance -> Res.string.playback_trace_audio_advances
    LiveTraceEvent.AudioUnderrun -> Res.string.live_trace_audio_underrun
    LiveTraceEvent.ReloadSources -> Res.string.playback_trace_reload_sources
    LiveTraceEvent.ConfirmSource -> Res.string.playback_trace_source_confirmed
    LiveTraceEvent.Recovery -> Res.string.playback_trace_recovery
    LiveTraceEvent.Closed -> Res.string.live_trace_closed
}
