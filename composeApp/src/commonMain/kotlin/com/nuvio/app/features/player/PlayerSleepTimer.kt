package com.nuvio.app.features.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.LIVE_PREFIX
import com.nuvio.app.features.party.PartyRepository
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

// Belongs to the player session, never a profile preference. Switching engines
// or refreshing an expiring link must not restart the countdown.
internal data class SleepEpisode(val parent: String, val season: Int?, val episode: Int?)

internal sealed interface PlayerSleepTimer {
    data class Countdown(val deadline: TimeMark) : PlayerSleepTimer {
        fun remainingMs(): Long = (-deadline.elapsedNow()).inWholeMilliseconds.coerceAtLeast(0L)
    }
    data class AtEnd(val target: SleepEpisode) : PlayerSleepTimer
    // A late snapshot near the credits must not launch the next episode after a timed pause.
    data class Paused(val target: SleepEpisode) : PlayerSleepTimer
}

private val PlayerScreenRuntime.sleepEpisode: SleepEpisode
    get() = SleepEpisode(parentMetaId, activeSeasonNumber, activeEpisodeNumber)

internal fun PlayerScreenRuntime.blocksAutoAdvanceForSleep(): Boolean {
    if (showSleepTimerDialog) return true
    return when (val timer = sleepTimer) {
        null -> false
        is PlayerSleepTimer.Countdown -> timer.deadline.hasPassedNow()
        is PlayerSleepTimer.AtEnd -> timer.target == sleepEpisode
        is PlayerSleepTimer.Paused -> timer.target == sleepEpisode
    }
}

internal fun PlayerScreenRuntime.setSleepTimer(timer: PlayerSleepTimer?) {
    showSleepTimerDialog = false
    controlsActivityTick++
    sleepTimer = timer
    if (blocksAutoAdvanceForSleep()) {
        if (nextEpisodeAutoPlayAutomatic) cancelNextEpisodeAutoPlay()
        cancelNextEpisodePreload()
        showNextEpisodeCard = false
    }
}

internal fun PlayerScreenRuntime.finishSleepEpisode() {
    val timer = sleepTimer as? PlayerSleepTimer.AtEnd ?: return
    if (timer.target == sleepEpisode) setSleepTimer(PlayerSleepTimer.Paused(timer.target))
}

internal fun PlayerScreenRuntime.expireSleepTimer(timer: PlayerSleepTimer.Countdown) {
    if (sleepTimer !== timer || !timer.deadline.hasPassedNow()) return
    if (PartyRepository.state.value.party != null || playbackSnapshot.isLive || parentMetaId.startsWith(LIVE_PREFIX)) {
        setSleepTimer(null)
        return
    }
    setSleepTimer(PlayerSleepTimer.Paused(sleepEpisode))
    shouldPlay = false
    playerController?.pause()
    controlsVisible = !playerControlsLocked
}

@Composable
internal fun PlayerScreenRuntime.BindSleepTimer() {
    val current = sleepTimer
    if (current == null && !showSleepTimerDialog) return
    val party by PartyRepository.state.collectAsStateWithLifecycle()
    val live by remember(this) { derivedStateOf { playbackSnapshot.isLive } }
    val available = !live && party.party == null && !parentMetaId.startsWith(LIVE_PREFIX)
    val episode = sleepEpisode
    LaunchedEffect(current, available, episode) {
        if (!available) {
            setSleepTimer(null)
            return@LaunchedEffect
        }
        when (current) {
            null -> Unit
            is PlayerSleepTimer.AtEnd -> if (current.target != episode) setSleepTimer(null)
            is PlayerSleepTimer.Paused -> if (current.target != episode) setSleepTimer(null)
            is PlayerSleepTimer.Countdown -> {
                while (!current.deadline.hasPassedNow()) delay(current.remainingMs().coerceAtLeast(1L))
                expireSleepTimer(current)
            }
        }
    }
}

internal class SleepTimerControl(val active: Boolean, val open: () -> Unit) {
    val tint: Color @Composable get() = if (active) MaterialTheme.colorScheme.primary else Color.White
    val label: String @Composable get() = stringResource(
        if (active) Res.string.player_sleep_active else Res.string.player_sleep_title,
    )
}

@Composable
internal fun PlayerScreenRuntime.sleepControl(available: Boolean): SleepTimerControl? {
    if (!available) return null
    val timer = sleepTimer
    val active = timer is PlayerSleepTimer.Countdown || timer is PlayerSleepTimer.AtEnd
    if (showSleepTimerDialog) {
        SleepTimerDialog(
            timer = timer,
            isEpisode = activeSeasonNumber != null && activeEpisodeNumber != null,
            onDismiss = {
                showSleepTimerDialog = false
                controlsActivityTick++
            },
            onMinutes = { setSleepTimer(PlayerSleepTimer.Countdown(TimeSource.Monotonic.markNow() + it.minutes)) },
            onEnd = { setSleepTimer(PlayerSleepTimer.AtEnd(sleepEpisode)) },
            onCancel = { setSleepTimer(null) },
        )
    }
    return remember(this, active) { SleepTimerControl(active) {
        showSleepTimerDialog = true
        controlsActivityTick++
    } }
}

@Composable
internal fun SleepTimerDialog(
    timer: PlayerSleepTimer?,
    isEpisode: Boolean,
    onDismiss: () -> Unit,
    onMinutes: (Int) -> Unit,
    onEnd: () -> Unit,
    onCancel: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Rounded.Bedtime, null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(Res.string.player_sleep_title), style = MaterialTheme.typography.titleLarge)
                }
                val status = when (timer) {
                    is PlayerSleepTimer.Countdown -> {
                        val remaining by produceState(timer.remainingMs(), timer) {
                            while (value > 0L) {
                                delay(minOf(value, 1_000L))
                                value = timer.remainingMs()
                            }
                        }
                        val seconds = (remaining + 999L) / 1_000L
                        stringResource(Res.string.player_sleep_remaining,
                            (seconds / 60L).toString() + ":" + (seconds % 60L).toString().padStart(2, '0'))
                    }
                    is PlayerSleepTimer.AtEnd -> stringResource(Res.string.player_sleep_end_status)
                    else -> stringResource(Res.string.player_sleep_hint)
                }
                Text(status, style = MaterialTheme.typography.bodyMedium)
                for (row in listOf(listOf(15, 30, 45), listOf(60, 90))) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (minutes in row) {
                            OutlinedButton(
                                onClick = { onMinutes(minutes) },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                            ) { Text(stringResource(Res.string.player_sleep_minutes, minutes)) }
                        }
                    }
                }
                if (isEpisode) {
                    OutlinedButton(onClick = onEnd, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.player_sleep_end))
                    }
                }
                if (timer is PlayerSleepTimer.Countdown || timer is PlayerSleepTimer.AtEnd) {
                    TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.player_sleep_cancel))
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(Res.string.player_sleep_close))
                }
            }
        }
    }
}
