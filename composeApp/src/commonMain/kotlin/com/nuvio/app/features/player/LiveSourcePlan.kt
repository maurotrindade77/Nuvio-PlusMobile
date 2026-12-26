package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamSearchSessions
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.hasExpiredPlaybackTimestamp
import com.nuvio.app.features.streams.epochMs
import io.ktor.http.Url
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

/** Read a new representation without touching either the HTTP or source selection cache. */
internal object LiveLookupKey : CoroutineContext.Key<LiveLookup>
internal object LiveLookup : AbstractCoroutineContextElement(LiveLookupKey)

internal fun lookupDelayMs(reserve: Long): Long? =
    if (reserve < 5_000L) null else maxOf(2_000L, reserve - 9_000L)

internal class LiveChoices(val same: StreamItem?, val alternate: StreamItem?)

internal class LiveSourcePlan {
    private var received = 0L
    private var network = 0L
    private var pending: StreamItem? = null
    private var tried = false
    private var switched = false
    val switchedSource get() = switched
    val awaitingSecondFailure get() = tried && !switched && pending != null

    fun first(choices: LiveChoices, receivedAt: Long, now: Long, generation: Long): StreamItem? {
        if (tried || now - receivedAt !in 0L..15_000L) return null
        tried = true
        network = generation
        received = receivedAt
        pending = choices.alternate
        return choices.same
    }

    fun second(now: Long, generation: Long): StreamItem? {
        val result = pending
        pending = null
        if (!tried || switched || generation != network || now - received !in 0L..30_000L) return null
        switched = true
        return result
    }

    fun invalidate() { pending = null }
    fun stable() {
        pending = null
        tried = false
        switched = false
    }
}

internal fun StreamItem.safeLiveUrl(): String? {
    val target = playableDirectUrl ?: return null
    if (!target.startsWith("https://", true) || !validReplacementTarget(target) ||
        target.hasExpiredPlaybackTimestamp(epochMs()) || !isInstalledAddonStream ||
        externalUrl != null || infoHash != null || serverTarget != null || clientResolve != null ||
        debridResolved || nzbUrl != null || ytId != null) return null
    val host = Url(target).host.trim('[', ']').lowercase().trimEnd('.')
    if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") ||
        host == "0.0.0.0" || host == "::1" || host == "::" || '%' in host) return null
    if (':' in host && (host.startsWith("fc") || host.startsWith("fd") ||
            host.startsWith("fe80:") || host.startsWith("::ffff:"))) return null
    if (host.all { it.isDigit() || it == '.' }) {
        val parts = host.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }
        if (parts.size != 4 || parts[0] in setOf(0, 10, 127) || parts[0] >= 224 ||
            (parts[0] == 169 && parts[1] == 254) || (parts[0] == 172 && parts[1] in 16..31) ||
            (parts[0] == 192 && parts[1] == 168)) return null
    }
    return target
}

internal suspend fun PlayerScreenRuntime.prepareLiveChoices(onLookup: () -> Unit): LiveChoices? {
    val original = activeStream ?: return null
    val video = activeVideoId ?: return null
    val provider = activeProviderAddonId ?: return null
    val failed = activeSourceUrl
    if (parentMetaType != "tv" || activeSourceAudioUrl != null || original.addonId != provider ||
        original.safeLiveUrl() != failed || !credentialRenewal.reserveLookup()) return null
    onLookup()
    val streams = withContext(LiveLookup) { PlayerStreamsRepository.renewAddonSource("tv", video, provider) }
        .filter { it.addonId == provider && it.safeLiveUrl()?.let { url ->
            url.substringBefore('#') != failed.substringBefore('#') && credentialRenewal.accepts(url)
        } == true }
    val same = findCredentialRefreshCandidate(
        streams, failed, provider, activeProviderName, activeStreamTitle,
        currentStreamBingeGroup, expectedFilename = original.behaviorHints.filename,
        canResolveDebrid = { false },
    )
    val settings = playerSettingsUiState
    val allowAlternative = settings.streamAutoPlayFallbackActive && autoSelectedSourceUrl == failed &&
        sourceFallbackAttempts < settings.streamAutoPlayFallbackMaxSources
    val fallback = streams.filter { item ->
        allowAlternative &&
        item !== same && item.playableDirectUrl?.substringBefore('#') != same?.playableDirectUrl?.substringBefore('#') &&
            !original.name.isNullOrBlank() && original.streamLabel != original.addonName &&
            !item.name.isNullOrBlank() && item.streamLabel != item.addonName &&
            !item.streamLabel.trim().equals(original.streamLabel.trim(), ignoreCase = true) &&
            findCredentialRefreshCandidate(
                listOf(item), failed, provider, activeProviderName, activeStreamTitle,
                currentStreamBingeGroup, expectedFilename = original.behaviorHints.filename,
                canResolveDebrid = { false },
            ) == null
    }
    val alternative = if (fallback.isEmpty()) null else nextSourceFallbackCandidate(
        fallback, settings, sourceFallbackTriedKeys, provider, null,
    )
    return if (same == null && alternative == null) null else LiveChoices(same, alternative)
}

internal fun PlayerScreenRuntime.applyLiveChoice(item: StreamItem, session: LiveManifestSession): Boolean {
    val video = activeVideoId ?: return false
    val url = item.safeLiveUrl() ?: return false
    if (item.addonId != activeProviderAddonId || !credentialRenewal.accepts(url) ||
        url.substringBefore('#') == activeSourceUrl.substringBefore('#')) return false
    if (session.plan.switchedSource) {
        if (!playerSettingsUiState.streamAutoPlayFallbackActive || autoSelectedSourceUrl != activeSourceUrl ||
            sourceFallbackAttempts >= playerSettingsUiState.streamAutoPlayFallbackMaxSources) return false
        sourceFallbackAttempts++
        item.playerSourceIdentityKey()?.let(sourceFallbackTriedKeys::add)
    }
    StreamSearchSessions.forgetLiveLink(ProfileRepository.activeProfileId, video, activeSourceUrl)
    credentialRenewal.reject(activeSourceUrl)
    rememberCurrentTrackPreferenceForEngineSwitch(AndroidPlaybackEngine.ExoPlayer)
    recordPlaybackSourceAction(PlaybackSourceAction.RecoverSource)
    playReplacementSource(item, url, video)
    activeInitialPositionMs = 0L
    activeInitialProgressFraction = null
    renewedManifest = activePlaybackKey to session
    pendingEngineSwitchTrackPreference = pendingEngineSwitchTrackPreference?.copy(sourceIdentity = activePlaybackIdentity)
    return true
}
