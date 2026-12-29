package com.nuvio.app.features.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.MobileUsage
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.sync.ContentDiagnostics
import com.nuvio.app.core.sync.MetadataOutcome
import com.nuvio.app.core.sync.ContentOperation
import com.nuvio.app.features.player.*
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.formatBytes
import com.nuvio.app.playbackOwner
import com.nuvio.app.safeLabel
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun logOwner(): String {
    val auth by AuthRepository.state.collectAsStateWithLifecycle()
    val profiles by ProfileRepository.state.collectAsStateWithLifecycle()
    return remember(auth, profiles.activeProfile) { playbackOwner() }
}

@Composable
internal fun PlaybackLogSettings(isTablet: Boolean) {
    val owner = logOwner()
    var open by remember(owner) { mutableStateOf(false) }
    SettingsNavigationRow(
        title = stringResource(Res.string.log_title),
        description = stringResource(Res.string.log_about),
        isTablet = isTablet,
        onClick = { open = true },
    )
    if (open) key(owner) {
        Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                PlaybackLogPanel(owner) { open = false }
            }
        }
    }
}

@Composable
internal fun PlaybackLogPanel(owner: String, close: () -> Unit) {
    var history by remember { mutableStateOf<List<PlaybackLog>?>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(owner) {
        history = PlaybackLogs.recent(owner)
        loading = false
    }
    Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(Res.string.log_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = close) { Text(stringResource(Res.string.action_close)) }
        }
        if (failure) Text(stringResource(Res.string.player_clear_failed), color = MaterialTheme.colorScheme.error)
        val records = history
        val record = records?.getOrNull(index)
        when {
            loading -> CircularProgressIndicator()
            records == null -> Text(stringResource(Res.string.log_unavailable))
            record == null -> Text(stringResource(Res.string.log_empty))
            else -> key(record.id) {
                LogDetails(record, owner, index, records.size, { index = it }, { confirm = true })
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { if (!busy) confirm = false },
        title = { Text(stringResource(Res.string.log_clear)) },
        text = { Text(stringResource(Res.string.log_confirm)) },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { confirm = false }) { Text(stringResource(Res.string.action_cancel)) }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    failure = !PlaybackLogs.clearFor(owner)
                    if (!failure) {
                        index = 0
                        history = emptyList()
                    }
                    busy = false
                    confirm = false
                }
            }) { Text(stringResource(Res.string.log_clear)) }
        },
    )
}

@Composable
private fun LogDetails(
    log: PlaybackLog, owner: String, index: Int, size: Int, select: (Int) -> Unit, clear: () -> Unit,
) {
    var names by remember { mutableStateOf(false) }
    var section by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { names = false }
    val ledger by MobileUsage.data.collectAsStateWithLifecycle()
    val visit = ledger.profile(owner).history.firstOrNull { it.session == log.visit }
    val tabs = listOf(Res.string.log_summary, Res.string.log_attempts, Res.string.log_events, Res.string.log_context)
    key(section) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.log_session, index + 1, size))
                    if (size > 1) {
                        TextButton(enabled = index > 0, onClick = { select(index - 1) }) { Text(stringResource(Res.string.log_newer)) }
                        TextButton(enabled = index < size - 1, onClick = { select(index + 1) }) { Text(stringResource(Res.string.log_older)) }
                    }
                }
                val date = remember(log.started) { DateFormat.getDateTimeInstance().format(Date(log.started)) }
                val kind = stringResource(when (log.kind) {
                    "LIVE" -> Res.string.log_live
                    "MOVIE" -> Res.string.log_movie
                    "EPISODE" -> Res.string.log_episode
                    else -> Res.string.log_media
                })
                Text("$date · $kind · v${log.version}", style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (log.closed) Res.string.log_closed else Res.string.log_partial))
                if (log.contextPending) Text(stringResource(Res.string.log_pending))
                if (names && visit != null && playbackOwner() == owner) {
                    Text(listOf(visit.title, visit.source).map(::safeLabel).filter { it.isNotBlank() }.joinToString(" · "))
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if (visit != null) TextButton(onClick = { names = !names }) {
                        Text(stringResource(if (names) Res.string.log_hide else Res.string.log_show))
                    }
                    TextButton(onClick = clear) {
                        Text(stringResource(Res.string.log_clear), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tabs.forEachIndexed { i, title ->
                        FilterChip(selected = section == i, onClick = { section = i }, label = { Text(stringResource(title)) })
                    }
                }
            }
            when (section) {
                0 -> item { LogSummary(log) }
                1 -> items(log.attempts) { LogAttemptDetails(it) }
                2 -> items(log.facts) { fact ->
                    val label = when {
                        fact.mark -> stringResource(Res.string.log_marked)
                        fact.failed -> stringResource(Res.string.log_network_error)
                        fact.live == LiveTraceEvent.ManifestReady -> stringResource(fact.live.label(), fact.detail ?: 0)
                        fact.live != null -> listOfNotNull(
                            stringResource(fact.live.label()), fact.status?.let { "HTTP $it" },
                            fact.detail?.let {
                                if (fact.live == LiveTraceEvent.Handoff) {
                                    stringResource(if (it == 1) Res.string.log_applied else Res.string.log_default)
                                } else ms(it.toLong())
                            },
                            fact.ahead?.let { "+${ms(it)}" },
                        ).joinToString(" · ")
                        fact.status != null -> "HTTP ${fact.status} · ${fact.resource ?: "—"}"
                        fact.event == PlaybackTraceEvent.DNS_FAILURE -> stringResource(Res.string.log_dns_error)
                        fact.event == PlaybackTraceEvent.DECODER -> stringResource(Res.string.log_decoder)
                        fact.event != null -> stringResource(fact.event.label())
                        else -> "—"
                    }
                    Text("+${fact.at} ms · #${fact.attempt} · $label",
                        color = when {
                            fact.mark -> MaterialTheme.colorScheme.primary
                            fact.failed || (fact.status ?: 0) >= 400 || fact.event == PlaybackTraceEvent.ERROR ->
                                MaterialTheme.colorScheme.error
                            else -> LocalContentColor.current
                        })
                }
                3 -> {
                    item {
                        Text(stringResource(Res.string.log_context_help))
                        if (log.samples.any { it.estimatedFrame != null }) {
                            Text("V≈ · " + stringResource(Res.string.log_estimate))
                        }
                    }
                    items(log.samples) { row ->
                        val video = row.video?.toString() ?: row.estimatedFrame?.let { "≈$it" } ?: "—"
                        val sound = row.audio?.toString() ?: row.audioPts?.let { "$it ms" } ?: "—"
                        Text("+${row.at} ms · #${row.attempt} · ${row.state}\n" +
                            "P ${row.position} · +${row.ahead ?: "—"} · V $video · A $sound · ${row.bytes ?: "—"} B",
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (section == 1 && log.attempts.isEmpty() || section == 2 && log.facts.isEmpty() ||
                section == 3 && log.samples.isEmpty()) item { Text(stringResource(Res.string.log_no_details)) }
            if (log.omitted > 0) item { Text(stringResource(Res.string.log_omitted, log.omitted)) }
            item { Text(stringResource(Res.string.log_notice), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

private fun elapsed(ms: Long) = String.format(Locale.ROOT, "%02d:%02d:%02d", ms / 3600000, ms / 60000 % 60, ms / 1000 % 60)
private fun ms(value: Long?) = value?.let { "$it ms" } ?: "—"

@Composable
private fun LogSummary(log: PlaybackLog) = with(log.totals) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(log.attempts.map { it.engine + " · " + it.protocol }.distinct().joinToString(" / "))
            Text(stringResource(Res.string.log_duration, elapsed(log.duration), elapsed(played)))
            Text(stringResource(Res.string.log_volume, log.received?.let(::formatBytes) ?: "—"))
            if (log.received != null && log.received > 0 && log.duration >= 1000) {
                val rate = String.format(Locale.getDefault(), "%.2f Mbit/s", log.received * 0.008 / log.duration)
                Text(stringResource(Res.string.log_rate, rate))
            }
            Text(stringResource(Res.string.log_totals, preparations, changes, marks))
            Text(stringResource(Res.string.log_waits, buffers, ms(waited), recoveries))
            Text(stringResource(Res.string.log_http, responses, misses, redirects))
            Text(stringResource(Res.string.log_errors, errors, failures, cancelled))
        }
    }
}

@Composable
private fun LogAttemptDetails(row: LogAttempt) = with(row) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val network = when (transport) {
                1 -> "Wi-Fi"
                2 -> stringResource(Res.string.log_mobile)
                else -> "—"
            }
            Text("#$id · $engine · $protocol · $network", style = MaterialTheme.typography.titleMedium)
            Text("+$start ms · ${ms(elapsed)}")
            transfer?.let { change ->
                val reason = stringResource(when (change.basis) {
                    SceneBasis.SEGMENT -> Res.string.scene_segment
                    SceneBasis.RANGES -> Res.string.scene_ranges
                    SceneBasis.CONTENT -> Res.string.scene_content
                    SceneBasis.PREVIOUS_PAIR -> Res.string.scene_previous
                    SceneBasis.MANUAL_DELAY -> Res.string.scene_manual
                    SceneBasis.WINDOW_DELAY -> Res.string.scene_window
                    SceneBasis.DEFAULT -> Res.string.scene_default
                    SceneBasis.USER_COMMAND -> Res.string.scene_command
                    SceneBasis.ENGINE -> Res.string.scene_engine
                })
                Text(stringResource(Res.string.scene_reason, reason, ms(change.decisionMs)))
                Text(stringResource(Res.string.scene_map, ms(change.requested), ms(change.target), ms(change.margin)))
                val frame = firstFrame?.let { start + it - change.offset }?.takeIf { it >= 0 }
                Text(stringResource(Res.string.scene_output, ms(frame), ms(change.jointMs)))
            }
            val dns = if (cloudflare) "Cloudflare" else stringResource(Res.string.dns_mode_system)
            Text(stringResource(Res.string.log_dns, dns, observed ?: "—", ms(lookupMs)))
            Text(stringResource(Res.string.log_frame, ms(firstFrame), seeks, waits))
            val size = if (width != null && height != null) "$width × $height" else null
            val video = listOfNotNull(size, mime, decoder, software?.let { if (it) "SW" else "HW" }).joinToString(" · ")
            Text(stringResource(Res.string.log_video, video.ifBlank { "—" }, dropped?.toString() ?: "—"))
            hevc?.let { item ->
                val profile = when (item.profile) {
                    1 -> "Main"
                    2 -> "Main 10"
                    else -> item.profile?.toString() ?: "—"
                }
                val level = item.level?.let { "${it / 30}.${it % 30 / 3}" } ?: "—"
                val tier = when (item.tier) { "H" -> "High"; "L" -> "Main"; else -> "—" }
                val mode = item.hardware?.let { if (it) "HW" else "SW" } ?: "—"
                Text("HEVC $profile · $level ($tier) · ${item.width ?: "—"}×${item.height ?: "—"} · ${item.fps ?: "—"} fps")
                Text("${item.component ?: "—"} · $mode")
                Text(stringResource(Res.string.hevc_capabilities, item.compatible?.toString() ?: "—", item.available?.toString() ?: "—"))
                item.error?.let { code ->
                    val reason = when (item.action) {
                        HevcAction.PLATFORM -> Res.string.hevc_retry_platform
                        HevcAction.EXHAUSTED -> Res.string.hevc_exhausted
                        else -> Res.string.hevc_standard
                    }
                    Text(stringResource(reason))
                    Text(stringResource(Res.string.hevc_failure, code, item.support?.toString() ?: "—", item.platformError?.toString() ?: "—"))
                }
            }
            if (audio != null && subtitles != null) {
                Text(stringResource(Res.string.log_tracks) + " · $selectedAudio/$audio · $selectedSubtitles/$subtitles")
            }
            Text(stringResource(Res.string.log_http, responses, misses, redirects))
            Text(stringResource(Res.string.log_errors, errors, failures, cancelled))
        }
    }
}

@Composable
internal fun ContentLogSettings(isTablet: Boolean) {
    val owner = logOwner()
    var open by remember(owner) { mutableStateOf(false) }
    SettingsNavigationRow(
        title = stringResource(Res.string.content_log_title),
        description = stringResource(Res.string.content_log_about),
        isTablet = isTablet,
        onClick = { open = true },
    )
    if (!open) return
    val samples by ContentDiagnostics.recent.collectAsStateWithLifecycle()
    val stats by ContentDiagnostics.addonStats.collectAsStateWithLifecycle()
    val metadata by ContentDiagnostics.metadata.collectAsStateWithLifecycle()
    val waits by ContentDiagnostics.serverWaits.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(Res.string.content_log_title)) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text(stringResource(Res.string.content_log_scope)) }
                item { Text(stringResource(Res.string.content_log_traffic, stats.sent, stats.avoided, stats.cancelled, stats.deferred)) }
                item { Text(stringResource(Res.string.content_log_stream_searches, stats.streamRequests, stats.repeated, stats.resumed)) }
                items(metadata) { sample ->
                    val reason = when (sample.outcome) {
                        MetadataOutcome.Complete -> Res.string.content_log_meta_complete
                        MetadataOutcome.Partial -> Res.string.content_log_meta_partial
                        MetadataOutcome.Recovered -> Res.string.content_log_meta_recovered
                        MetadataOutcome.NoProvider -> Res.string.content_log_meta_noprovider
                        MetadataOutcome.Timeout -> Res.string.content_log_meta_timeout
                        MetadataOutcome.Unauthorized -> Res.string.content_log_meta_unauthorized
                        MetadataOutcome.Limited -> Res.string.content_log_meta_limited
                        MetadataOutcome.Unavailable -> Res.string.content_log_meta_unavailable
                        MetadataOutcome.Invalid -> Res.string.content_log_meta_invalid
                        MetadataOutcome.Network -> Res.string.content_log_meta_network
                    }
                    Text(stringResource(Res.string.content_log_meta, stringResource(reason), sample.elapsedMs, sample.episodes))
                }
                if (waits.isNotEmpty()) {
                    item { Text(stringResource(Res.string.content_log_wait_scope)) }
                    items(waits) { wait ->
                        Text(stringResource(Res.string.content_log_wait,
                            wait.number, wait.homePeakMs, wait.networkPeakMs, wait.networkSamples))
                    }
                }
                items(samples) { sample ->
                    val label = when (sample.operation) {
                        ContentOperation.Home -> Res.string.content_log_home
                        ContentOperation.Panel -> Res.string.content_log_panel
                        ContentOperation.Profile -> Res.string.content_log_profile
                        ContentOperation.Activity -> Res.string.content_log_activity
                        ContentOperation.Watch -> Res.string.content_log_watch
                        ContentOperation.Library -> Res.string.content_log_library
                    }
                    Column {
                        Text("${stringResource(label)} · ${sample.elapsedMs} ms", style = MaterialTheme.typography.titleSmall)
                        if (sample.operation == ContentOperation.Home) {
                            Text(stringResource(Res.string.content_log_rows,
                                sample.firstRowMs?.toString() ?: "—", sample.reads, sample.reused))
                        }
                        Text(stringResource(Res.string.content_log_failures, sample.failures))
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { ContentDiagnostics.clear() }, enabled = samples.isNotEmpty() || waits.isNotEmpty() || metadata.isNotEmpty() || stats != com.nuvio.app.core.sync.AddonStats()) {
                Text(stringResource(Res.string.log_clear))
            }
        },
        confirmButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(Res.string.action_close)) }
        },
    )
}
