package com.nuvio.app.features.streams

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.fetchPlaybackAddonStreamsResponse
import com.nuvio.app.features.debrid.LocalDebridAvailabilityService
import com.nuvio.app.features.player.PlaybackHttpConfiguration
import com.nuvio.app.features.player.PlaybackHttpPolicy
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.pluginContentId
import com.nuvio.app.features.servers.ServerStreamSource
import com.nuvio.app.features.usenet.UsenetStreamSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.tv_switch_wait
import nuvio.composeapp.generated.resources.streams_failed_to_load_scraper
import org.jetbrains.compose.resources.getString

/** One source search: the same title, episode and source setup for the same profile. */
internal data class StreamSearchKey(
    val profileId: Int,
    val type: String,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
    val sourceConfiguration: String,
    val httpRevision: Long = 0L,
)

/** The addons, servers and plugin scrapers one search queries. */
internal class StreamSearchTargets(
    val type: String,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
    val streamAddons: List<InstalledStreamAddonTarget>,
    val serverSources: List<ServerStreamSource>,
    val pluginProviderGroups: List<PluginProviderGroup>,
    /** The built-in Usenet search, when it is set up and can search this title. */
    val usenetSource: UsenetStreamSource? = null,
    /** The debrid account streams are checked with, as the checked streams are kept with the search. */
    val debridConfiguration: String = LocalDebridAvailabilityService.cacheCheckConfiguration(),
    val httpConfiguration: PlaybackHttpConfiguration = PlaybackHttpPolicy.state.value,
) {
    val totalTasks: Int
        get() = streamAddons.size + serverSources.size + pluginProviderGroups.sumOf { it.scrapers.size } +
            (if (usenetSource != null) 1 else 0)

    /** Changes whenever the queried sources or the debrid account change, so a search for an older setup is not reused. */
    val sourceConfiguration: String
        get() = buildList {
            streamAddons.forEach { add("addon:${it.addonId}") }
            serverSources.forEach { add("server:${it.addonId}") }
            usenetSource?.let { add("usenet:${it.configurationKey}") }
            pluginProviderGroups.forEach { group ->
                add("plugin:${group.addonId}:${group.scrapers.joinToString(",") { it.id }}")
            }
            add("debrid:$debridConfiguration")
            add("http:${httpConfiguration.revision}")
        }.joinToString("|")
}

/**
 * Keeps source searches alive independently of the screens that show them, so the stream screen,
 * the player's sources panel and the next-episode search share one search per title and episode.
 * A search in progress is joined, and a finished one is reused for a short time. Results are
 * memory-only because addon links may expire.
 */
internal object StreamSearchSessions {
    private const val COMPLETED_TTL_MS = 15 * 60 * 1_000L
    private const val LIVE_TTL_MS = 30_000L
    private const val MAX_SESSIONS = 12

    private val log = Logger.withTag("StreamSearchSessions")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val sessions = LinkedHashMap<StreamSearchKey, Session>()

    init {
        scope.launch {
            PlaybackHttpPolicy.state.collect { configuration ->
                mutex.withLock {
                    // A rapid Allow -> Block -> Allow can advance again while the mutex is held.
                    if (configuration != PlaybackHttpPolicy.state.value) return@withLock
                    val obsolete = sessions.filterKeys { it.httpRevision != configuration.revision }.keys
                    obsolete.forEach { sessions.remove(it)?.cancel() }
                }
            }
        }
    }

    private data class Progress(
        val completions: List<StreamLoadCompletion> = emptyList(),
        val isComplete: Boolean = false,
    )

    private class Session(val totalTasks: Int) {
        val progress = MutableStateFlow(Progress())
        var job: Job? = null
        var completedAtMs: Long? = null
        var invalidated = false
    }

    /**
     * Emits every result of the search for [targets], first the ones that already arrived and
     * then new ones, and completes when the search ends. A new search starts only when none is
     * held for the same request or [forceRefresh] is set.
     */
    fun search(
        profileId: Int,
        targets: StreamSearchTargets,
        forceRefresh: Boolean,
    ): Flow<StreamLoadCompletion> = flow {
        val key = StreamSearchKey(
            profileId = profileId,
            type = targets.type,
            videoId = targets.videoId,
            season = targets.season,
            episode = targets.episode,
            sourceConfiguration = targets.sourceConfiguration,
            httpRevision = targets.httpConfiguration.revision,
        )
        if (targets.httpConfiguration != PlaybackHttpPolicy.state.value) return@flow
        val session = acquire(key, targets, forceRefresh)
        var emitted = 0
        emitAll(
            session.progress.combine(PlaybackHttpPolicy.state) { progress, config -> progress to config }
                .transformWhile { (progress, configuration) ->
                    if (configuration != targets.httpConfiguration) return@transformWhile false
                    while (emitted < progress.completions.size) {
                        if (PlaybackHttpPolicy.state.value != configuration) return@transformWhile false
                        emit(progress.completions[emitted])
                        emitted++
                    }
                    !progress.isComplete
                },
        )
    }

    /** A rejected URL must not be offered again by the short-lived live result cache. */
    fun forgetLiveLink(profileId: Int, videoId: String, failed: String) {
        scope.launch {
            mutex.withLock {
                val entries = sessions.entries.iterator()
                while (entries.hasNext()) {
                    val (key, session) = entries.next()
                    if (key.profileId != profileId || key.videoId != videoId || key.type != "tv") continue
                    if (session.progress.value.completions.any { completion ->
                        completion is StreamLoadCompletion.Addon && completion.group.streams.any {
                            it.playableDirectUrl?.substringBefore('#') == failed.substringBefore('#')
                        }
                    }) entries.remove()
                }
            }
        }
    }

    /** Drops every held search, for example after the source setup or the profile changed. */
    suspend fun clear() = mutex.withLock {
        sessions.values.forEach { it.cancel() }
        sessions.clear()
    }

    private suspend fun acquire(key: StreamSearchKey, targets: StreamSearchTargets, forceRefresh: Boolean): Session {
        var created: Session? = null
        val selected = mutex.withLock {
            removeExpiredLocked()
            removeObsoleteLocked(key)
            if (forceRefresh) {
                sessions.remove(key)?.cancel()
            } else {
                sessions[key]?.let { existing ->
                    log.d { "Joining source search for ${key.type} ${key.videoId}" }
                    return@withLock existing
                }
            }
            Session(targets.totalTasks).also { session ->
                session.job = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        coroutineScope {
                            launchStreamSearchTasks(key.profileId, targets, forceRefresh) { completion ->
                                if (PlaybackHttpPolicy.state.value == targets.httpConfiguration) {
                                    session.progress.update { it.copy(completions = it.completions + completion) }
                                }
                            }
                        }
                    } finally {
                        complete(key, session)
                    }
                }
                sessions[key] = session
                trimLocked()
                created = session
            }
        }
        withContext(NonCancellable) { created?.job?.start() }
        return selected
    }

    private suspend fun complete(key: StreamSearchKey, session: Session) {
        session.progress.update { it.copy(isComplete = true) }
        if (session.invalidated) return
        mutex.withLock {
            if (sessions[key] !== session) return@withLock
            val hasResults = session.progress.value.completions.any { completion ->
                when (completion) {
                    is StreamLoadCompletion.Addon -> completion.group.streams.isNotEmpty()
                    is StreamLoadCompletion.PluginScraper -> completion.streams.isNotEmpty()
                }
            }
            if (hasResults) session.completedAtMs = epochMs() else sessions.remove(key)
        }
    }

    private fun removeExpiredLocked() {
        val now = epochMs()
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val (iteratorKey, session) = iterator.next()
            val completedAt = session.completedAtMs ?: continue
            val live = iteratorKey.type == "tv"
            val expiredLink = live && session.progress.value.completions.any { result ->
                result is StreamLoadCompletion.Addon && result.group.streams.any {
                    it.playableDirectUrl?.hasExpiredPlaybackTimestamp(now) == true
                }
            }
            val ttl = if (live) LIVE_TTL_MS else COMPLETED_TTL_MS
            if (expiredLink || now - completedAt !in 0L until ttl) {
                iterator.remove()
                session.cancel()
            }
        }
    }

    /** Another profile's searches, and searches for the same episode with an older source setup, are dropped. */
    private fun removeObsoleteLocked(requested: StreamSearchKey) {
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val (existing, session) = iterator.next()
            val otherProfile = existing.profileId != requested.profileId
            val sameEpisode = existing.type == requested.type &&
                existing.videoId == requested.videoId &&
                existing.season == requested.season &&
                existing.episode == requested.episode
            if (otherProfile || (sameEpisode && existing.sourceConfiguration != requested.sourceConfiguration)) {
                iterator.remove()
                session.cancel()
            }
        }
    }

    private fun trimLocked() {
        while (sessions.size > MAX_SESSIONS) {
            val oldest = sessions.entries.iterator()
            if (!oldest.hasNext()) return
            val session = oldest.next().value
            oldest.remove()
            session.cancel()
        }
    }

    private fun Session.cancel() {
        invalidated = true
        progress.update { it.copy(isComplete = true) }
        job?.cancel()
    }
}

/** Queries every addon, server and plugin scraper of [targets] in parallel and reports each result. */
internal suspend fun fetchInstalledAddonStreams(
    addon: InstalledStreamAddonTarget,
    type: String,
    videoId: String,
    forceRefresh: Boolean,
    httpConfiguration: PlaybackHttpConfiguration = PlaybackHttpPolicy.state.value,
): List<StreamItem> {
    val url = buildAddonResourceUrl(
        manifestUrl = addon.manifest.transportUrl,
        resource = "stream",
        type = type,
        id = videoId,
    )
    return StreamParser.parse(
        payload = fetchPlaybackAddonStreamsResponse(url, forceRefresh, httpConfiguration),
        addonName = addon.addonName,
        addonId = addon.addonId,
        addonLogo = addon.manifest.logoUrl,
    )
}

private fun CoroutineScope.launchStreamSearchTasks(
    profileId: Int,
    targets: StreamSearchTargets,
    forceRefresh: Boolean,
    onCompletion: (StreamLoadCompletion) -> Unit,
) {
    val log = Logger.withTag("StreamSearch")
    targets.streamAddons.forEach { addon ->
        launch {
            if (targets.type == "tv") {
                val wait = tvChannelRequests.reserve(profileId, addon.manifest.transportUrl, targets.videoId)
                if (wait > 0) {
                    val message = getString(Res.string.tv_switch_wait, ((wait + 999) / 1000).toInt())
                    onCompletion(StreamLoadCompletion.Addon(
                        AddonStreamGroup(addon.addonName, addon.addonId, emptyList(), error = message, tvDeferred = true),
                    ))
                    return@launch
                }
            }
            val group = runCatchingUnlessCancelled {
                fetchInstalledAddonStreams(
                    addon, targets.type, targets.videoId, forceRefresh || targets.type == "tv", targets.httpConfiguration,
                )
            }.fold(
                onSuccess = { streams ->
                    log.d { "Got ${streams.size} streams from ${addon.addonName}" }
                    AddonStreamGroup(addon.addonName, addon.addonId, streams, isLoading = false)
                },
                onFailure = { error ->
                    log.w(error) { "Failed to fetch streams from ${addon.addonName}" }
                    AddonStreamGroup(addon.addonName, addon.addonId, emptyList(), isLoading = false, error = error.message)
                },
            )
            onCompletion(StreamLoadCompletion.Addon(group.withDebridAvailability()))
        }
    }

    targets.serverSources.forEach { source ->
        launch { onCompletion(StreamLoadCompletion.Addon(source.load())) }
    }

    targets.usenetSource?.let { source ->
        // Each update replaces the group; it stays loading until every indexer answered.
        launch { source.search().collect { group -> onCompletion(StreamLoadCompletion.Addon(group)) } }
    }

    targets.pluginProviderGroups.forEach { providerGroup ->
        providerGroup.scrapers.forEach { scraper ->
            launch {
                val completion = PluginRepository.executeScraper(
                    scraper = scraper,
                    tmdbId = pluginContentId(
                        videoId = targets.videoId,
                        season = targets.season,
                        episode = targets.episode,
                    ),
                    mediaType = targets.type,
                    season = targets.season,
                    episode = targets.episode,
                ).fold(
                    onSuccess = { results ->
                        StreamLoadCompletion.PluginScraper(
                            addonId = providerGroup.addonId,
                            streams = results.map { result ->
                                result.toStreamItem(
                                    scraper = scraper,
                                    addonName = providerGroup.addonName,
                                    addonId = providerGroup.addonId,
                                    includeScraperNameInSubtitle = false,
                                )
                            },
                            error = null,
                        )
                    },
                    onFailure = { error ->
                        log.w(error) { "Plugin scraper failed: ${scraper.name}" }
                        StreamLoadCompletion.PluginScraper(
                            addonId = providerGroup.addonId,
                            streams = emptyList(),
                            error = error.message ?: getString(Res.string.streams_failed_to_load_scraper, scraper.name),
                        )
                    },
                )
                onCompletion(completion)
            }
        }
    }
}

/**
 * Checks which torrents of an installed addon are cached with the debrid service, once per search
 * as on TV, so every screen joining the search gets the checked streams instead of asking again.
 * A failed check leaves the streams unchecked rather than ending the whole search.
 */
private suspend fun AddonStreamGroup.withDebridAvailability(): AddonStreamGroup {
    if (streams.isEmpty()) return this
    val eligibleGroupIds = setOf(addonId)
    if (!LocalDebridAvailabilityService.hasPendingCacheCheck(listOf(this), eligibleGroupIds)) return this
    val checking = LocalDebridAvailabilityService.markChecking(listOf(this), eligibleGroupIds).firstOrNull() ?: this
    return runCatchingUnlessCancelled {
        LocalDebridAvailabilityService.annotateCachedAvailability(listOf(checking), eligibleGroupIds).firstOrNull()
    }.getOrNull() ?: this
}

/** Ends the loading state of sources a dropped search never reported. */
internal fun StreamsUiState.withoutPendingGroups(): StreamsUiState {
    if (groups.none { it.isLoading } && !isAnyLoading) return this
    val settled = groups.map { group -> if (group.isLoading) group.copy(isLoading = false) else group }
    return copy(
        groups = settled,
        isAnyLoading = false,
        emptyStateReason = settled.toEmptyStateReason(anyLoading = false),
    )
}
