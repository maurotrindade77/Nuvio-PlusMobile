package com.nuvio.app

import androidx.compose.runtime.Composable
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.profiles.ProfilePinCrypto
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession

internal fun opaque(value: String) = ProfilePinCrypto.sha256Hex(value)

internal fun playbackOwner(profileId: Int = ProfileRepository.activeProfileId): String {
    val account = (AuthRepository.state.value as? AuthState.Authenticated)?.userId
        ?: ProfileRepository.state.value.activeProfile?.userId ?: "guest"
    return opaque(ProfileScopedKey.of("playback:$account", profileId))
}

internal fun ManagedAddon.tvOrigin() = opaque("$manifestUrl|"+manifest?.id)

internal interface PlaybackUsage {
    fun receive(bytes: Long)
    fun openBody(): (Long, String?) -> Unit
    fun finish()
    fun observe(snapshot: PlayerPlaybackSnapshot, generation: Any)
    fun torrent(generation: Long, received: Long, uploaded: Long, exclusive: Boolean)
    fun flush()
}

internal interface MobilePlayback {
    fun readTitleFilter(key: String): String? = null
    fun writeTitleFilter(key: String, payload: String?) = Unit
    fun startLog(profileId: Int, usage: PlaybackUsage?): com.nuvio.app.features.player.PlaybackJournal? = null
    fun delete(owner: String)
    fun rating(season: Int, number: Int, provider: String?, byId: Boolean)
    @Composable
    fun Channels(open: (MetaPreview) -> Unit, manage: () -> Unit)
    fun start(launch: Long?, media: WatchProgressPlaybackSession, local: Boolean): PlaybackUsage?
}

internal var mobilePlayback: MobilePlayback? = null
internal val tvReselect = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
internal const val LIVE_PREFIX = "live-tv:"
