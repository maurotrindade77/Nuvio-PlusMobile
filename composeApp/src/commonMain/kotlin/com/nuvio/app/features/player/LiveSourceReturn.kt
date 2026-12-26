package com.nuvio.app.features.player

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.opaque
import com.nuvio.app.playbackOwner
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

// Never retain a StreamItem, URL, request headers or a provider's installation URL for undo.
internal class LiveSourceReturn(
    private val owner: String, private val request: String, private val revision: Long,
    previous: String, provider: String?, destination: String,
) {
    private val old = opaque(previous)
    private val origin = provider?.let(::opaque)
    private val next = opaque(destination)
    private val policy = PlaybackHttpPolicy.state.value

    fun current(activeOwner: String, token: String, currentRevision: Long, playing: String) =
        owner == activeOwner && request == token && currentRevision == revision &&
            next == opaque(playing) && policy == PlaybackHttpPolicy.state.value

    fun resolve(state: StreamsUiState, enabled: (String) -> Boolean): StreamItem? {
        if (state.requestToken != request || old == next || origin == null) return null
        val group = state.groups.singleOrNull { opaque(it.addonId) == origin } ?: return null
        if (group.error != null || !enabled(group.addonId)) return null
        return group.streams.singleOrNull {
            it.addonId == group.addonId && it.safeLiveUrl()?.let(::opaque) == old
        }
    }
}

private fun PlayerScreenRuntime.liveRequest() =
    "$profileId::${contentType ?: parentMetaType}::$activeVideoId::$activeSeasonNumber::$activeEpisodeNumber"

internal fun PlayerScreenRuntime.returnOption(destination: String) = LiveSourceReturn(
    playbackOwner(profileId), liveRequest(), sourceRevision + 1, activeSourceUrl, activeProviderAddonId, destination,
)

@Composable
internal fun PlayerScreenRuntime.LiveSwitchMessage() {
    val channel = switchingChannel ?: return
    val option = channel.notice ?: return
    val active by ProfileRepository.state.collectAsStateWithLifecycle()
    val addons by AddonRepository.uiState.collectAsStateWithLifecycle()
    val state by PlayerStreamsRepository.sourceState.collectAsStateWithLifecycle()
    val accessibility = LocalAccessibilityManager.current
    val duration = accessibility?.calculateRecommendedTimeoutMillis(5500L, false, true, true) ?: 5500L
    fun current() = switchingChannel === channel && channel.notice === option &&
        ProfileRepository.activeProfileId == profileId &&
        option.current(playbackOwner(), liveRequest(), sourceRevision, activeSourceUrl)
    fun candidate(data: StreamsUiState) = option.resolve(data) { id ->
        AddonRepository.uiState.value.addons.enabledAddons().any { addon ->
            addon.manifest?.let { addon.streamAddonInstanceId(it.id) == id } == true
        }
    }
    val valid = current()
    LaunchedEffect(option, valid, active.activeProfile, duration) {
        if (valid) delay(duration)
        if (channel.notice === option) channel.notice = null
    }
    if (!valid || playerControlsLocked || isPanelOpen) return
    val offered = remember(state, addons, option) { candidate(state) != null }
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.TopCenter) {
        Snackbar(
            modifier = Modifier.widthIn(max = 520.dp),
            action = if (offered) {
                {
                    TextButton(onClick = {
                        if (!current() || partyBlocksControl()) return@TextButton
                        val fresh = candidate(PlayerStreamsRepository.sourceState.value)
                        channel.notice = null
                        if (fresh != null) switchToSource(fresh, returning = true)
                    }) { Text(stringResource(Res.string.live_return_previous), color = MaterialTheme.colorScheme.inversePrimary) }
                }
            } else null,
        ) { Text(stringResource(Res.string.live_scene_uncertain)) }
    }
}
