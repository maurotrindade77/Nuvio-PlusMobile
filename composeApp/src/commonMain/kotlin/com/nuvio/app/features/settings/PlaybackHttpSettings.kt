package com.nuvio.app.features.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PlaybackHttpSettings(isTablet: Boolean) {
    val policy by PlaybackHttpPolicy.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val saveError = stringResource(Res.string.playback_http_save_error)
    var choosing by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    fun save(mode: PlaybackHttpMode) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                if (!withContext(Dispatchers.Default) { PlaybackHttpPolicy.save(mode) }) {
                    NuvioToastController.show(saveError)
                }
            } finally {
                saving = false
            }
        }
    }

    SettingsNavigationRow(
        title = stringResource(Res.string.playback_http_title),
        description = stringResource(policy.mode.label()),
        isTablet = isTablet,
        onClick = { if (!saving) choosing = true },
    )
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(stringResource(Res.string.playback_http_title)) },
            text = {
                Column {
                    Text(stringResource(Res.string.playback_http_scope))
                    for (mode in PlaybackHttpMode.entries) {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable {
                                choosing = false
                                if (mode == PlaybackHttpMode.AlwaysAllow && policy.mode != mode) confirming = true
                                else save(mode)
                            }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = policy.mode == mode, onClick = null)
                            Text(stringResource(mode.label()), Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { choosing = false }) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(Res.string.playback_http_always)) },
            text = { Text(stringResource(Res.string.playback_http_warning)) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    save(PlaybackHttpMode.AlwaysAllow)
                }) { Text(stringResource(Res.string.playback_http_always)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text(stringResource(Res.string.action_cancel)) }
            },
        )
    }
}

private fun PlaybackHttpMode.label() = when (this) {
    PlaybackHttpMode.Block -> Res.string.playback_http_block
    PlaybackHttpMode.Ask -> Res.string.playback_http_ask
    PlaybackHttpMode.AlwaysAllow -> Res.string.playback_http_always
}
