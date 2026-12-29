package com.nuvio.app.features.streams

import co.touchlab.kermit.Logger
import com.nuvio.app.core.sync.ContentDiagnostics
import com.nuvio.app.features.addons.AddonAccess
import com.nuvio.app.features.addons.StreamDemand
import com.nuvio.app.features.addons.StreamFreshness
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.fetchPlaybackAddonStreamsResponse
import com.nuvio.app.features.debrid.LocalDebridAvailabilityService
import com.nuvio.app.features.player.PlaybackHttpConfiguration
import com.nuvio.app.features.player.PlaybackHttpPolicy
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.pluginContentId
import com.nuvio.app.features.servers.ServerStreamSource
import com.nuvio.app.features.usenet.UsenetStreamSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.streams_failed_to_load_scraper
import nuvio.composeapp.generated.resources.tv_switch_wait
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
    val preference: EpisodePreference? = null,
    val installations: List<Any?> = emptyList(),
)

internal class EpisodePreference(
    val addonId: String,
    val accepts: (List<StreamItem>) -> Boolean,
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
 * Keeps a shared search while any consumer is interested, so the stream screen,
 * the player's sources panel and the next-episode search share one search per title and episode.
 * A search in progress is joined, and a finished one is reused for a short time. Results are
 * memory-only because addon links may expire.
 */
internal object StreamSearchSessions {
    private const val COMPLETED_TTL_MS = 15 * 60 * 1_000L
    private const val LIVE_TTL_MS = 30_000L
    private const val MAX_SESSIONS = 12
    private const val HANDOFF_MS = 200L
    private const val REATTACH_MS = 2_400L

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

    private class Session(val totalTasks: Int, val demand: StreamDemand?) {
        val progress = MutableStateFlow(Progress())
        var job: Job? = null
        var completedAtMs: Long? = null
        var readers = 1
        var retirement: Job? = null
        val emptyUntil = MutableStateFlow(Long.MAX_VALUE)
        var emptyExpiry: Long? = null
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
        preference: EpisodePreference? = null,
    ): Flow<StreamLoadCompletion> = flow {
        val access = targets.streamAddons.map { addon ->
            AddonAccess.forRequest(addon.manifestUrl.ifEmpty { addon.manifest.transportUrl })
        }
        val key = StreamSearchKey(
            profileId = profileId,
            type = targets.type,
            videoId = targets.videoId,
            season = targets.season,
            episode = targets.episode,
            sourceConfiguration = targets.sourceConfiguration,
            httpRevision = targets.httpConfiguration.revision,
            preference = preference,
            installations = access.map { it?.permit },
        )
        if (targets.httpConfiguration != PlaybackHttpPolicy.state.value) return@flow
        val (heldKey, session) = acquire(key, targets, forceRefresh, access)
        try {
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
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    session.readers--
                    if (sessions[heldKey] === session && session.readers == 0 && !session.progress.value.isComplete) {
                        session.retirement = retireWhenIdle(heldKey, session)
                    }
                }
            }
        }
    }

    // A view handoff gets the original grace period. Once it elapses, only an
    // existing VOD search with a usable result can survive briefly. No HTTP
    // response is stored here. The transport removes unsent calls from its queue.
    private fun retireWhenIdle(key: StreamSearchKey, session: Session) = scope.launch {
        delay(HANDOFF_MS)
        val owner = coroutineContext[Job]
        fun detached() = sessions[key] === session && session.readers == 0 && session.retirement === owner
        mutex.withLock {
            if (!detached() || session.progress.value.isComplete) return@launch
            val demand = session.demand
            if (demand == null || !demand.supported.value || session.progress.value.completions.none {
                it is StreamLoadCompletion.Addon && it.group.streams.isNotEmpty()
            }) {
                sessions.remove(key)
                session.cancel()
                return@launch
            }
            demand.paused.value = true
        }
        delay(REATTACH_MS - HANDOFF_MS)
        mutex.withLock {
            if (detached()) {
                sessions.remove(key)
                session.cancel()
            }
        }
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

    private suspend fun acquire(
        key: StreamSearchKey,
        targets: StreamSearchTargets,
        forceRefresh: Boolean,
        access: List<AddonAccess?>,
    ): Pair<StreamSearchKey, Session> {
        var created: Session? = null
        val selected = mutex.withLock {
            removeExpiredLocked()
            removeObsoleteLocked(key)
            if (forceRefresh) {
                sessions.remove(key)?.cancel()
            } else {
                // A full search also serves autoplay. A shortlist cannot serve the manual sheet.
                val full = key.copy(preference = null)
                val heldKey = if (full in sessions) full else key
                sessions[heldKey]?.let { existing ->
                    existing.retirement?.cancel()
                    existing.retirement = null
                    val resumed = existing.demand?.paused?.value == true
                    existing.demand?.paused?.value = false
                    existing.readers++
                    if (resumed) {
                        ContentDiagnostics.resumed(existing.progress.value.completions.size)
                    } else {
                        ContentDiagnostics.avoided(targets.streamAddons.size)
                    }
                    return@withLock heldKey to existing
                }
            }
            val canPause = key.type != "tv" && !forceRefresh && key.preference == null &&
                targets.streamAddons.size > 1 && targets.streamAddons.size == targets.totalTasks
            val session = Session(targets.totalTasks, if (canPause) StreamDemand() else null).also { session ->
                session.job = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        coroutineScope {
                            launchStreamSearchTasks(
                                key.profileId, targets, forceRefresh, key.preference, session.emptyUntil, session.demand, access,
                            ) { completion ->
                                if (PlaybackHttpPolicy.state.value == targets.httpConfiguration) {
                                    session.progress.update { it.copy(completions = it.completions + completion) }
                                }
                            }
                        }
                    } finally {
                        withContext(NonCancellable) { complete(key, session) }
                    }
                }
                sessions[key] = session
                trimLocked()
                created = session
            }
            key to session
        }
        withContext(NonCancellable) { created?.job?.start() }
        return selected
    }

    private suspend fun complete(key: StreamSearchKey, session: Session) {
        mutex.withLock {
            session.progress.update { it.copy(isComplete = true) }
            if (sessions[key] !== session) return@withLock
            val hasResults = session.progress.value.completions.any { completion ->
                when (completion) {
                    is StreamLoadCompletion.Addon -> completion.group.streams.isNotEmpty()
                    is StreamLoadCompletion.PluginScraper -> completion.streams.isNotEmpty()
                }
            }
            val now = epochMs()
            val deadline = session.emptyUntil.value
            val results = session.progress.value.completions
            if (key.preference != null) {
                sessions.remove(key)
                val full = key.copy(preference = null)
                // If the preference missed, all installed sources ran. Reuse that complete result.
                if (results.size == session.totalTasks && hasResults && full !in sessions &&
                    results.all { it is StreamLoadCompletion.Addon && !it.group.isLoading }
                ) {
                    session.completedAtMs = now
                    sessions[full] = session
                }
                return@withLock
            }
            when {
                hasResults -> session.completedAtMs = now
                key.type != "tv" && deadline in (now + 1) until Long.MAX_VALUE &&
                    results.size == session.totalTasks && results.all {
                        it is StreamLoadCompletion.Addon && it.group.error == null
                    } -> {
                        session.completedAtMs = now
                        session.emptyExpiry = deadline
                    }
                else -> sessions.remove(key)
            }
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
            if (expiredLink || now >= (session.emptyExpiry ?: Long.MAX_VALUE) || now - completedAt !in 0L until ttl) {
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
            val changed = existing.sourceConfiguration != requested.sourceConfiguration ||
                existing.installations != requested.installations
            if (otherProfile || (sameEpisode && changed)) {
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
        retirement?.cancel()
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
    val payload = fetchPlaybackAddonStreamsResponse(url, forceRefresh, httpConfiguration)
    val freshness = kotlin.coroutines.coroutineContext[StreamFreshness]
    if (freshness != null && freshness.freshUntilMs > 0L) {
        val obj = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
        if ((obj?.get("streams") as? JsonArray)?.isEmpty() != true || obj.containsKey("error")) {
            freshness.freshUntilMs = 0L
        }
    }
    return StreamParser.parse(
        payload = payload,
        addonName = addon.addonName,
        addonId = addon.addonId,
        addonLogo = addon.manifest.logoUrl,
    )
}

private fun CoroutineScope.launchStreamSearchTasks(
    profileId: Int,
    targets: StreamSearchTargets,
    forceRefresh: Boolean,
    preference: EpisodePreference?,
    emptyUntil: MutableStateFlow<Long>,
    demand: StreamDemand?,
    permissions: List<AddonAccess?>,
    onCompletion: (StreamLoadCompletion) -> Unit,
) {
    val log = Logger.withTag("StreamSearch")
    if (targets.streamAddons.size != targets.totalTasks) emptyUntil.value = 0L
    val first = preference?.takeIf { pref ->
        targets.type == "series" && !forceRefresh && targets.streamAddons.any { it.addonId == pref.addonId }
    }
    val decision = CompletableDeferred<Boolean>()
    targets.streamAddons.zip(permissions).sortedByDescending { it.first.addonId == first?.addonId }.forEach { (addon, access) ->
        val freshness = StreamFreshness(demand)
        launch(if (access == null) freshness else freshness + access) {
            if (first != null && addon.addonId != first.addonId &&
                withTimeoutOrNull(350L) { decision.await() } == true
            ) {
                ContentDiagnostics.avoided()
                return@launch
            }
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
                if (access?.allowed() == false || (addon.manifestUrl.isNotEmpty() && access == null)) {
                    ContentDiagnostics.cancelled()
                    error("Add-on disabled")
                }
                fetchInstalledAddonStreams(
                    addon, targets.type, targets.videoId, forceRefresh || targets.type == "tv", targets.httpConfiguration,
                )
            }.fold(
                onSuccess = { streams ->
                    AddonStreamGroup(addon.addonName, addon.addonId, streams, isLoading = false)
                },
                onFailure = { error ->
                    log.w { "Stream lookup failed" }
                    AddonStreamGroup(addon.addonName, addon.addonId, emptyList(), isLoading = false, error = error.message)
                },
            )
            emptyUntil.update { minOf(it, freshness.freshUntilMs) }
            val checked = group.withDebridAvailability(demand)
            if (first != null && addon.addonId == first.addonId) {
                decision.complete(checked.streams.isNotEmpty() && first.accepts(checked.streams))
            }
            onCompletion(StreamLoadCompletion.Addon(checked))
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
                        log.w { "Plugin scraper failed" }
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
private suspend fun AddonStreamGroup.withDebridAvailability(demand: StreamDemand?): AddonStreamGroup {
    if (streams.isEmpty()) return this
    val eligibleGroupIds = setOf(addonId)
    if (!LocalDebridAvailabilityService.hasPendingCacheCheck(listOf(this), eligibleGroupIds)) return this
    demand?.awaitReader()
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
