package com.nuvio.app.features.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.network.AppDns
import com.nuvio.app.core.network.CloudflareDns
import com.nuvio.app.core.network.DnsDiagnostic
import com.nuvio.app.features.player.LivePlaybackTrace
import com.nuvio.app.features.player.PlaybackAttemptTrace
import com.nuvio.app.features.player.PlaybackLogs
import com.nuvio.app.features.player.PlaybackTraceEvent
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidDnsSettings(
    isTablet: Boolean,
    diagnostics: StateFlow<DnsDiagnostic.Snapshot> = AppDns.diagnostic,
    runDiagnostic: () -> Unit = AppDns::test,
) {
    var showUsage by rememberSaveable { mutableStateOf(false) }
    if (showUsage) com.nuvio.app.UsagePanel { showUsage = false }
    val requested by AppDns.requestedCloudflare.collectAsStateWithLifecycle()
    val active = AppDns.activeCloudflare
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val saveError = stringResource(Res.string.dns_save_error)
    var saving by remember { mutableStateOf(false) }
    var showPlaybackTrace by rememberSaveable { mutableStateOf(false) }
    var showDiagnostic by rememberSaveable { mutableStateOf(false) }
    val activeMode = stringResource(if (active) Res.string.dns_mode_cloudflare else Res.string.dns_mode_system)
    val modeInfo = if (requested != active) {
        stringResource(Res.string.dns_active_pending, activeMode)
    } else {
        stringResource(Res.string.dns_active_mode, activeMode)
    }

    SettingsSection(title = stringResource(Res.string.log_section), isTablet = isTablet) {
        SettingsGroup(isTablet = isTablet) {
            SettingsNavigationRow(
                title = "Consumo de internet",
                description = "Aplicativo e reproduções deste perfil",
                isTablet = isTablet,
                onClick = { showUsage = true },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsSwitchRow(
                title = stringResource(Res.string.dns_cloudflare),
                description = modeInfo,
                checked = requested,
                enabled = !saving,
                isTablet = isTablet,
                onCheckedChange = { enabled ->
                    if (!saving) {
                        saving = true
                        scope.launch {
                            try {
                                val saved = withContext(Dispatchers.IO) { AppDns.setCloudflarePreference(enabled) }
                                if (!saved) Toast.makeText(context, saveError, Toast.LENGTH_SHORT).show()
                            } finally {
                                saving = false
                            }
                        }
                    }
                },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsNavigationRow(
                title = stringResource(Res.string.dns_test_title),
                description = stringResource(Res.string.dns_test_domain, CloudflareDns.PROBE_HOST),
                isTablet = isTablet,
                onClick = {
                    showDiagnostic = true
                    runDiagnostic()
                },
            )
            SettingsGroupDivider(isTablet = isTablet)
            SettingsNavigationRow(
                title = stringResource(Res.string.playback_trace_title),
                description = stringResource(Res.string.playback_trace_description),
                isTablet = isTablet,
                onClick = { showPlaybackTrace = true },
            )
            SettingsGroupDivider(isTablet = isTablet)
            LivePlaybackTraceSettings(isTablet)
            SettingsGroupDivider(isTablet = isTablet)
            ContentLogSettings(isTablet)
            SettingsGroupDivider(isTablet = isTablet)
            PlaybackLogSettings(isTablet)
            SettingsGroupDivider(isTablet = isTablet)
            ClearPlaybackDiagnostics(isTablet)
        }
    }
    if (showPlaybackTrace) {
        val profile by ProfileRepository.state.collectAsStateWithLifecycle()
        val recent by remember(profile.activeProfile) { mutableStateOf(PlaybackAttemptTrace.recent()) }
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = { showPlaybackTrace = false },
            title = { Text(stringResource(Res.string.playback_trace_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (recent.isEmpty()) {
                        Text(stringResource(Res.string.playback_trace_empty))
                    } else {
                        Text(stringResource(Res.string.playback_trace_unavailable))
                    }
                    for ((index, summary) in recent.withIndex()) {
                        val dnsMode = stringResource(
                            if (summary.cloudflare) Res.string.dns_mode_cloudflare else Res.string.dns_mode_system,
                        )
                        Text(
                            stringResource(Res.string.playback_trace_summary, index + 1, summary.engine, dnsMode, summary.duration),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text("Sessão ${summary.session.take(8)} • ${summary.origin}")
                        for (sample in summary.samples) {
                            sample.detail?.let { detail ->
                                Text(detail + (sample.elapsedMs?.let { " • duração ${it} ms" } ?: ""))
                            }
                            Text(stringResource(Res.string.playback_trace_sample, stringResource(sample.event.label()), sample.ms))
                            sample.positionMs?.let { position ->
                                val ahead = sample.bufferedAheadMs
                                Text(
                                    if (ahead == null) stringResource(Res.string.playback_trace_position, position)
                                    else stringResource(Res.string.playback_trace_position_buffer, position, ahead),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            },
            dismissButton = {
                Column {
                    TextButton(enabled = recent.isNotEmpty(), onClick = {
                        val text = recent.joinToString("\n") { summary ->
                            buildString {
                                appendLine("${summary.session.take(8)} • ${summary.engine} • ${summary.origin} • ${summary.duration} ms")
                                summary.samples.forEach { sample ->
                                    append("+${sample.ms} ms ${sample.event} ${sample.detail.orEmpty()}")
                                    sample.elapsedMs?.let { append(" duração=${it}ms") }
                                    sample.positionMs?.let { append(" posição=${it}ms") }
                                    sample.bufferedAheadMs?.let { append(" buffer=${it}ms") }
                                    appendLine()
                                }
                            }
                        }
                        context.getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText("Nuvio", text))
                    }) { Text("Copiar detalhes") }

                }
            },
            confirmButton = {
                TextButton(onClick = { showPlaybackTrace = false }) { Text(stringResource(Res.string.action_close)) }
            },
        )
    }
    if (showDiagnostic) {
        DnsDiagnosticDialog(
            activeMode = activeMode,
            restartPending = requested != active,
            diagnostics = diagnostics,
            onRetry = runDiagnostic,
            onClose = { showDiagnostic = false },
        )
    }
}

@Composable
private fun DnsDiagnosticDialog(
    activeMode: String,
    restartPending: Boolean,
    diagnostics: StateFlow<DnsDiagnostic.Snapshot>,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    val snapshot by diagnostics.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(Res.string.dns_test_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(Res.string.dns_test_domain, CloudflareDns.PROBE_HOST))
                Text(stringResource(Res.string.dns_test_mode, activeMode))
                if (restartPending) Text(stringResource(Res.string.dns_test_pending))
                when (snapshot.phase) {
                    DnsDiagnostic.Phase.IDLE, DnsDiagnostic.Phase.RUNNING -> {
                        Text(stringResource(Res.string.dns_test_running))
                        if (snapshot.attempt > 0) Text(stringResource(Res.string.dns_test_attempt, snapshot.attempt))
                    }
                    DnsDiagnostic.Phase.NETWORK_CHANGED -> Text(stringResource(Res.string.dns_test_network_changed))
                    DnsDiagnostic.Phase.DONE -> {
                        val result = snapshot.result
                        val outcome = when (DnsDiagnostic.outcome(result)) {
                            DnsDiagnostic.Outcome.WORKING -> Res.string.dns_test_working
                            DnsDiagnostic.Outcome.PARTIAL -> Res.string.dns_test_partial
                            DnsDiagnostic.Outcome.NO_ADDRESSES -> Res.string.dns_test_no_addresses
                            DnsDiagnostic.Outcome.NO_RESPONSE -> Res.string.dns_test_no_response
                        }
                        Text(stringResource(outcome), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(Res.string.dns_test_attempt_duration, snapshot.attempt, result.elapsedMs))
                        DnsQueryResult(stringResource(Res.string.dns_test_ipv4), result.a)
                        DnsQueryResult(stringResource(Res.string.dns_test_ipv6), result.aaaa)
                    }
                }
                Text(stringResource(Res.string.dns_test_scope))
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text(stringResource(Res.string.dns_test_close)) }
        },
        dismissButton = {
            TextButton(onClick = onRetry, enabled = !snapshot.inProgress) {
                Text(stringResource(Res.string.dns_test_retry))
            }
        },
    )
}

@Composable
private fun DnsQueryResult(type: String, report: CloudflareDns.QueryReport) {
    val route = report.route
    val server = route?.let { CloudflareDns.ENDPOINTS[it] }.orEmpty()
    val routeLabel = if (route != null && route > 0) {
        stringResource(Res.string.dns_query_alternate_route, server)
    } else {
        server
    }
    val label = when (report.status) {
        CloudflareDns.QueryStatus.ADDRESSES ->
            stringResource(Res.string.dns_query_addresses, type, routeLabel, report.elapsedMs)
        CloudflareDns.QueryStatus.NO_ADDRESSES ->
            stringResource(Res.string.dns_query_no_addresses, type, routeLabel, report.elapsedMs)
        CloudflareDns.QueryStatus.TIMEOUT ->
            stringResource(Res.string.dns_query_timeout, type, report.elapsedMs)
        CloudflareDns.QueryStatus.NO_RESPONSE ->
            stringResource(Res.string.dns_query_no_response, type, report.elapsedMs)
    }
    Text(label)
    if (report.addresses.isNotEmpty()) {
        Text(report.addresses.joinToString(", "), style = MaterialTheme.typography.bodySmall)
    }
}

internal fun PlaybackTraceEvent.label() = when (this) {
    PlaybackTraceEvent.DNS_FAILURE -> Res.string.playback_trace_error
    PlaybackTraceEvent.CONNECTION -> Res.string.playback_trace_connect
    PlaybackTraceEvent.DECODER -> Res.string.playback_trace_ready
    PlaybackTraceEvent.P2P -> Res.string.playback_trace_buffering
    PlaybackTraceEvent.DNS -> Res.string.playback_trace_dns
    PlaybackTraceEvent.DNS_END -> Res.string.playback_trace_dns_end
    PlaybackTraceEvent.CONNECT -> Res.string.playback_trace_connect
    PlaybackTraceEvent.TLS -> Res.string.playback_trace_tls
    PlaybackTraceEvent.TLS_END -> Res.string.playback_trace_tls_end
    PlaybackTraceEvent.RESPONSE -> Res.string.playback_trace_response
    PlaybackTraceEvent.READY -> Res.string.playback_trace_ready
    PlaybackTraceEvent.FIRST_FRAME -> Res.string.playback_trace_first_frame
    PlaybackTraceEvent.AUDIO_ADVANCES -> Res.string.playback_trace_audio_advances
    PlaybackTraceEvent.BUFFERING -> Res.string.playback_trace_buffering
    PlaybackTraceEvent.RESUME -> Res.string.playback_trace_resume
    PlaybackTraceEvent.PAUSE -> Res.string.playback_trace_pause
    PlaybackTraceEvent.SEEK -> Res.string.playback_trace_seek
    PlaybackTraceEvent.NETWORK -> Res.string.playback_trace_network
    PlaybackTraceEvent.MIME_RETRY -> Res.string.playback_trace_mime_retry
    PlaybackTraceEvent.RECOVERY -> Res.string.playback_trace_recovery
    PlaybackTraceEvent.RELOAD_SOURCES -> Res.string.playback_trace_reload_sources
    PlaybackTraceEvent.SOURCE_CONFIRMED -> Res.string.playback_trace_source_confirmed
    PlaybackTraceEvent.POSITION_ADVANCES -> Res.string.playback_trace_position_advances
    PlaybackTraceEvent.ERROR -> Res.string.playback_trace_error
    PlaybackTraceEvent.ENDED -> Res.string.playback_trace_ended
}

@Composable
private fun ClearPlaybackDiagnostics(isTablet: Boolean) {
    val profile by ProfileRepository.state.collectAsStateWithLifecycle()
    val token = remember(profile.activeProfile) { LivePlaybackTrace.profileToken() }
    val owner = logOwner()
    val scope = rememberCoroutineScope()
    var confirm by remember(token, owner) { mutableStateOf(false) }
    var busy by remember(token, owner) { mutableStateOf(false) }
    var success by remember(token, owner) { mutableStateOf<Boolean?>(null) }
    SettingsNavigationRow(
        title = stringResource(Res.string.player_clear_diagnostics),
        description = stringResource(when (success) {
            true -> Res.string.player_clear_done
            false -> Res.string.player_clear_failed
            null -> Res.string.player_clear_scope
        }),
        isTablet = isTablet,
        onClick = { if (!busy) confirm = true },
    )
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(Res.string.player_clear_diagnostics)) },
        text = { Text(stringResource(Res.string.player_clear_scope)) },
        dismissButton = {
            TextButton(onClick = { confirm = false }) { Text(stringResource(Res.string.action_close)) }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                if (!busy) {
                    confirm = false
                    busy = true
                    success = null
                    scope.launch {
                        try {
                            success = withContext(Dispatchers.IO) {
                                val live = LivePlaybackTrace.clearFor(token)
                                val attempts = PlaybackAttemptTrace.clearFor(token)
                                PlaybackLogs.clearFor(owner) && live && attempts
                            }
                        } catch (cancel: kotlinx.coroutines.CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            success = false
                        } finally {
                            busy = false
                        }
                    }
                }
            }) { Text(stringResource(Res.string.player_clear_diagnostics)) }
        },
    )
}
