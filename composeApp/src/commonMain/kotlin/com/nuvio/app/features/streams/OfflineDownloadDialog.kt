package com.nuvio.app.features.streams

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.downloads.*
import com.nuvio.app.features.player.normalizeLanguageCode
import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal val LocalDownloadAction = staticCompositionLocalOf<((StreamItem) -> Unit)?> { null }

internal fun StreamItem.canDownloadVideo(): Boolean =
    playableDirectUrl?.isSupportedDownloadUrl() == true && streamType?.lowercase() !in
        setOf("live", "tv", "hls", "dash", "m3u8", "mpd", "application/vnd.apple.mpegurl", "application/dash+xml")

@Composable
internal fun OfflineDownloadDialog(
    stream: StreamItem,
    title: String,
    parentId: String,
    season: Int?,
    episode: Int?,
    dismiss: () -> Unit,
    confirm: (unmetered: Boolean, language: String, replace: Boolean, httpConsent: Boolean, pendingId: String?) -> Unit,
) {
    var unmetered by remember(stream) { mutableStateOf(true) }
    var language by remember(stream) { mutableStateOf("") }
    val policy by PlaybackHttpPolicy.state.collectAsStateWithLifecycle()
    val http = stream.playableDirectUrl?.startsWith("http://", true) == true
    var consent by remember(stream, policy) { mutableStateOf(false) }
    val allowed = !http || policy.mode == PlaybackHttpMode.AlwaysAllow || (policy.mode == PlaybackHttpMode.Ask && consent)
    val existing by DownloadsRepository.uiState.collectAsStateWithLifecycle()
    val matches = existing.items.filter { it.logicalContentKey == buildLogicalKey(parentId, season, episode) }
    val pending = matches.firstOrNull { it.status != DownloadStatus.Completed }
    val differentSource = pending != null && !pending.usesSource(stream)
    val queued = pending?.takeIf { !differentSource || it.status == DownloadStatus.Downloading }
    val needsConsent = queued?.stage == DownloadStage.HttpRedirect
    val blockHttp = policy.mode == PlaybackHttpMode.Block
    val size = stream.behaviorHints.videoSize?.takeIf { it > 0 }
    val available by produceState<Long?>(null, stream) {
        value = withContext(Dispatchers.Default) { DownloadsPlatformDownloader.availableSpace() }
    }
    val lowSpace = available?.let { it - 32L * 1024 * 1024 < (size ?: 0L) } == true
    val languages = remember(stream) {
        (listOf("", "pt", "en", "es") + stream.externalSubtitles.mapNotNull {
            normalizeLanguageCode(it.language)?.substringBefore('-')?.takeIf { code -> code.length in 2..3 }
        }).distinct()
    }
    val none = stringResource(Res.string.vod_none)
    fun label(code: String) = when (code) {
        "" -> none
        "pt" -> "Português"
        "en" -> "English"
        "es" -> "Español"
        else -> code.uppercase()
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(Res.string.streams_download_file)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                val number = if (season != null && episode != null) " • T$season E$episode" else ""
                Text(title + number, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(stream.streamLabel + " • " + (size?.let(::formatBytes) ?: stringResource(Res.string.vod_unknown)))
                if (queued != null) {
                    val total = queued.totalBytes?.takeIf { it > 0L }
                    val transferred = formatBytes(queued.downloadedBytes)
                    Text(if (total == null) transferred else "$transferred / ${formatBytes(total)}")
                    if (differentSource) {
                        Text(stringResource(Res.string.vod_pause_to_switch, queued.providerName))
                    } else {
                        queued.waitLabel()?.let { Text(stringResource(it)) }
                        queued.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                    if (needsConsent) {
                        if (blockHttp) Text(stringResource(Res.string.vod_http_block))
                        else {
                            Text(stringResource(Res.string.vod_http_redirect))
                            HttpConsentRow(consent) { consent = !consent }
                        }
                    } else Text(stringResource(Res.string.vod_status))
                } else {
                    available?.let { Text(stringResource(Res.string.vod_available, formatBytes(it))) }
                    if (lowSpace) Text(stringResource(Res.string.vod_no_space), color = MaterialTheme.colorScheme.error)
                    if (pending != null) Text(stringResource(Res.string.vod_switch_warning, pending.providerName))
                    if (matches.any { it.status == DownloadStatus.Completed }) {
                        Text(stringResource(Res.string.vod_ready), color = MaterialTheme.colorScheme.primary)
                    }
                    Row(Modifier.fillMaxWidth().clickable { unmetered = !unmetered }.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(unmetered, onCheckedChange = null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(Res.string.vod_network))
                    }
                    if (http && policy.mode == PlaybackHttpMode.Block) {
                        Text(stringResource(Res.string.vod_http_block), color = MaterialTheme.colorScheme.error)
                    } else if (http && policy.mode == PlaybackHttpMode.Ask) {
                        HttpConsentRow(consent) { consent = !consent }
                    }
                    Text(stringResource(Res.string.vod_subs), style = MaterialTheme.typography.labelLarge)
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(label(language) + " ▾")
                        }
                        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                            languages.forEach { code ->
                                DropdownMenuItem(text = { Text(label(code)) }, onClick = { language = code; expanded = false })
                            }
                        }
                    }
                    Text(stringResource(Res.string.vod_sub_hint), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(Res.string.vod_allowed), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (queued != null) {
                val label = when (queued.status) {
                    DownloadStatus.Downloading -> Res.string.compose_action_pause
                    DownloadStatus.Failed -> Res.string.action_retry
                    else -> Res.string.action_resume
                }
                Button(enabled = !needsConsent || (!blockHttp && consent), onClick = {
                    if (queued.status == DownloadStatus.Downloading) DownloadsRepository.pauseDownload(queued.id)
                    else DownloadsRepository.resumeDownload(queued.id, approveRedirect = needsConsent && consent)
                    if (!differentSource) dismiss()
                }) { Text(stringResource(label)) }
            } else Button(
                enabled = !lowSpace && allowed,
                onClick = { confirm(unmetered, language, matches.isNotEmpty(), consent, pending?.id) },
            ) {
                Text(stringResource(if (pending == null) Res.string.streams_download_file else Res.string.vod_switch))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(Res.string.action_cancel)) } },
    )
}

@Composable
private fun HttpConsentRow(checked: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(Res.string.vod_http_once))
    }
}
