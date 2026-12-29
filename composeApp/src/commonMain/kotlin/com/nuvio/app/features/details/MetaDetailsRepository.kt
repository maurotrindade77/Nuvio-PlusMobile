package com.nuvio.app.features.details

import co.touchlab.kermit.Logger
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.core.sync.ContentDiagnostics
import com.nuvio.app.core.sync.MetadataOutcome
import com.nuvio.app.features.addons.AddonHttpFailure
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonPause
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.addons.supportsResource
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.filterReleasedItems
import com.nuvio.app.features.mdblist.MdbListMetadataService
import com.nuvio.app.features.mdblist.MdbListSettingsRepository
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.servers.ServerUserStateProjection
import com.nuvio.app.features.servers.message
import com.nuvio.app.features.servers.serverFailure
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.trakt.MoreLikeThisSourcePreference
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktConnectionMode
import com.nuvio.app.features.trakt.TraktRelatedRepository
import com.nuvio.app.features.trakt.shouldUseTraktMoreLikeThis
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.opaque
import com.nuvio.app.playbackOwner
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object MetaDetailsRepository {
    // Keep provider coverage only in memory. A partial title can be augmented without
    // replaying successful requests when another compatible manifest becomes available.
    private data class Coverage(
        val lookup: String,
        val owner: String,
        val attempted: Set<String>,
        val interrupted: Set<String>,
        val incomplete: Set<String>,
        val ended: TimeMark,
        val pauseMs: Long,
    )

    private data class CachedMetaEntry(
        val baseMeta: MetaDetails,
        val coverage: Coverage? = null,
        val lookupId: String = baseMeta.id,
        val metaScreenMeta: MetaDetails? = null,
        val metaScreenSettingsFingerprint: String? = null,
    ) {
        constructor(base: MetaDetails, screen: MetaDetails?, fingerprint: String?) :
            this(base, metaScreenMeta = screen, metaScreenSettingsFingerprint = fingerprint)
    }

    private val log = Logger.withTag("MetaDetailsRepo")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _uiState = MutableStateFlow(MetaDetailsUiState())
    val uiState: StateFlow<MetaDetailsUiState> = _uiState.asStateFlow()
    private var activeRequestKey: String? = null
    private var activeLoad: Job? = null
    private var pendingCoverage: Coverage? = null
    private val cacheLock = SynchronizedObject()
    private val cachedMetaByRequestKey = mutableMapOf<String, CachedMetaEntry>()
    private fun cached(key: String) = synchronized(cacheLock) { cachedMetaByRequestKey[key] }
    private fun store(key: String, entry: CachedMetaEntry) = synchronized(cacheLock) {
        cachedMetaByRequestKey[key] = entry
    }

    fun load(type: String, id: String, manualRetry: Boolean = false) {
        if (manualRetry) pendingCoverage = null
        val requestKey = "$type:$id"
        if (activeRequestKey != requestKey) {
            activeLoad?.cancel()
            pendingCoverage = null
        }
        ServerItemRef.parse(id)?.let { ref ->
            loadServerMeta(requestKey, ref)
            return
        }
        val currentState = _uiState.value
        val mdbListSettings = MdbListSettingsRepository.snapshot()
        val metaScreenSettingsFingerprint = buildMetaScreenSettingsFingerprint(mdbListSettings)

        val previous = cached(requestKey)
        val retryPartial = previous?.coverage?.needsMore(type, opening = true) == true
        previous?.takeUnless { retryPartial }?.let { cachedEntry ->
            cachedEntry.metaScreenMeta
                ?.takeIf { cachedEntry.metaScreenSettingsFingerprint == metaScreenSettingsFingerprint }
                ?.let { cachedMeta ->
                    _uiState.value = MetaDetailsUiState(meta = cachedMeta.withUnreleasedFilter())
                    activeRequestKey = requestKey
                    return
                }

            val cachedBaseMeta = cachedEntry.baseMeta
            if (!shouldEnrichForMetaScreen(cachedBaseMeta, id, mdbListSettings)) {
                _uiState.value = MetaDetailsUiState(meta = cachedBaseMeta.withUnreleasedFilter())
                activeRequestKey = requestKey
                return
            }

            if (currentState.isLoading && activeRequestKey == requestKey) {
                return
            }

            activeRequestKey = requestKey
            _uiState.value = MetaDetailsUiState(
                isLoading = true,
                meta = cachedBaseMeta,
            )

            activeLoad = scope.launch {
                val enrichedMeta = withContext(Dispatchers.Default) {
                    enrichForMetaScreen(
                        meta = cachedBaseMeta,
                        fallbackItemId = id,
                        fallbackItemType = type,
                        settings = mdbListSettings,
                    )
                }
                store(requestKey, cachedEntry.copy(
                    metaScreenMeta = enrichedMeta,
                    metaScreenSettingsFingerprint = metaScreenSettingsFingerprint,
                ))
                _uiState.value = MetaDetailsUiState(meta = enrichedMeta.withUnreleasedFilter())
                activeRequestKey = requestKey
            }
            return
        }

        if (!retryPartial && currentState.meta?.type == type && currentState.meta.id == id && !currentState.isLoading) {
            activeRequestKey = requestKey
            return
        }

        if (currentState.isLoading && activeRequestKey == requestKey) {
            return
        }

        activeRequestKey = requestKey
        _uiState.value = MetaDetailsUiState(isLoading = true, meta = previous?.baseMeta)
        activeLoad = scope.launch {
            val entry = resolveTitle(type, id, previous, background = false, onMissing = { missing ->
                if (activeRequestKey == requestKey) pendingCoverage = missing
            }) { preview ->
                if (activeRequestKey == requestKey) {
                    _uiState.value = MetaDetailsUiState(isLoading = true, meta = preview.withUnreleasedFilter())
                }
            }
            if (entry == null) {
                val message = if (AddonRepository.uiState.value.addons.none { it.isActive })
                    Res.string.details_no_addon_meta else Res.string.details_load_failed_all_addons
                _uiState.value = MetaDetailsUiState(errorMessage = getString(message))
                return@launch
            }
            pendingCoverage = null
            publishLoadedMeta(requestKey, entry, entry.lookupId, type, mdbListSettings, metaScreenSettingsFingerprint)
        }
    }

    fun peek(type: String, id: String): MetaDetails? {
        val requestKey = "$type:$id"
        val currentMeta = _uiState.value.meta?.takeIf { it.type == type && it.id == id }
        if (currentMeta != null) return currentMeta

        val metaScreenSettingsFingerprint = buildMetaScreenSettingsFingerprint(MdbListSettingsRepository.snapshot())
        val cachedEntry = cached(requestKey) ?: return null
        val cachedMeta = cachedEntry.metaScreenMeta
            ?.takeIf { cachedEntry.metaScreenSettingsFingerprint == metaScreenSettingsFingerprint }
            ?: cachedEntry.baseMeta
        return cachedMeta.withUnreleasedFilter()
    }

    fun clear() {
        activeLoad?.cancel()
        activeLoad = null
        activeRequestKey = null
        pendingCoverage = null
        synchronized(cacheLock) { cachedMetaByRequestKey.clear() }
        _uiState.value = MetaDetailsUiState()
    }

    suspend fun fetch(type: String, id: String, cacheResult: Boolean = true): MetaDetails? {
        val requestKey = "$type:$id"
        val previous = cached(requestKey)
        if (previous != null && previous.coverage?.needsMore(type) != true) return previous.baseMeta
        ServerItemRef.parse(id)?.let { ref ->
            return runCatching { ServerCatalog.details(ref).meta }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
                ?.also { if (cacheResult) store(requestKey, CachedMetaEntry(baseMeta = it)) }
        }

        val result = resolveTitle(type, id, previous, background = true) {} ?: return null
        if (cacheResult) synchronized(cacheLock) {
            // Foreground and prefetch may finish in either order. Never replace the richer response.
            if (cachedMetaByRequestKey[requestKey] === previous) cachedMetaByRequestKey[requestKey] = result
        }
        return result.baseMeta
    }

    private fun AddonManifest.instanceKey() = opaque("$transportUrl|$id|$version")

    private fun Coverage.canRetry() = interrupted.isNotEmpty() && ended.elapsedNow().inWholeMilliseconds >= pauseMs
    // Revisit a legitimate partial answer only on a later opening. Never poll an empty season.
    private fun Coverage.partialExpired() = ended.elapsedNow().inWholeSeconds >= 60
    private fun Coverage.needsMore(type: String, opening: Boolean = false): Boolean {
        if (owner != playbackOwner()) return true
        val state = AddonRepository.uiState.value
        return findMetaManifests(state, type, lookup).any {
            val source = it.instanceKey()
            source !in attempted || (opening && canRetry() && source in interrupted) ||
                (opening && partialExpired() && source in incomplete)
        }
    }

    // Listen only while the title is visible. No polling. Allow one automatic recovery
    // for a transient failure and never treat a refusal or a valid empty result as one.
    suspend fun followVisible(type: String, id: String) {
        val key = "$type:$id"
        var retried = false
        try {
            if (activeRequestKey != key) load(type, id)
            combine(AddonRepository.uiState, uiState) { _, state -> state }.collectLatest { state ->
                if (activeRequestKey != key || state.isLoading) return@collectLatest
                val coverage = cached(key)?.coverage ?: pendingCoverage ?: return@collectLatest
                if (coverage.owner != playbackOwner()) return@collectLatest
                if (coverage.needsMore(type)) {
                    load(type, id)
                } else if (!retried && coverage.interrupted.isNotEmpty()) {
                    delay((coverage.pauseMs - coverage.ended.elapsedNow().inWholeMilliseconds).coerceAtLeast(0L))
                    if (activeRequestKey == key && (cached(key)?.coverage ?: pendingCoverage) === coverage && coverage.needsMore(type, true)) {
                        retried = true
                        load(type, id)
                    }
                }
            }
        } finally {
            if (activeRequestKey == key && _uiState.value.isLoading) {
                activeLoad?.cancel()
                activeLoad = null
                activeRequestKey = null
                _uiState.value = MetaDetailsUiState(meta = cached(key)?.baseMeta)
            }
        }
    }

    private fun needsDetails(type: String, item: MetaDetails): Boolean = when (normalizeMoreLikeThisType(type)) {
        "series" -> item.videos.none { it.season != null || it.episode != null }
        "movie" -> item.description.isNullOrBlank() && item.poster.isNullOrBlank() &&
            item.background.isNullOrBlank() && item.cast.isEmpty() && item.videos.isEmpty() &&
            item.genres.isEmpty() && item.trailers.isEmpty()
        else -> false
    }

    private suspend fun resolveTitle(
        type: String,
        id: String,
        previous: CachedMetaEntry?,
        background: Boolean,
        onMissing: (Coverage) -> Unit = {},
        onPreview: (MetaDetails) -> Unit,
    ): CachedMetaEntry? {
        val timer = ContentDiagnostics.start()
        val owner = playbackOwner()
        var pauseMs = 5_000L
        val prior = previous?.coverage ?: if (!background) pendingCoverage else null
        val coverage = prior?.takeIf { it.owner == owner }
        val lookup = coverage?.lookup ?: resolveMetaLookupId(id, type)
        val attempted = coverage?.attempted.orEmpty().toMutableSet()
        val interrupted = coverage?.interrupted.orEmpty().toMutableSet()
        val incomplete = coverage?.incomplete.orEmpty().toMutableSet()
        if (!background && coverage?.partialExpired() == true) {
            attempted.removeAll(incomplete)
            incomplete.clear()
        }
        if (!background && coverage?.canRetry() == true) {
            attempted.removeAll(interrupted)
            interrupted.clear()
        }
        var best = if (coverage == null) null else previous?.baseMeta
        var ready = findReadyMetaManifests(type, lookup)
        val started = TimeSource.Monotonic.markNow()
        while (true) {
            val seed = best
            var hasPreview = seed != null
            best = withContext(Dispatchers.Default) {
                mergeSources(type, ready, seed) { source ->
                    if (owner != playbackOwner()) throw CancellationException("Profile changed")
                    if (source !in findMetaManifests(AddonRepository.uiState.value, type, lookup) ||
                        !attempted.add(source.instanceKey())) return@mergeSources null
                    val readTimer = ContentDiagnostics.start()
                    val meta = try {
                        val result = if (background) withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                            tryFetchMeta(source, type, lookup)
                        } else tryFetchMeta(source, type, lookup, extendVisible = hasPreview)
                        if (result == null) {
                            ContentDiagnostics.metadata(readTimer, MetadataOutcome.Timeout)
                            interrupted += source.instanceKey()
                        }
                        result
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        val code = (error as? AddonHttpFailure)?.status ?: (error as? AddonPause)?.status
                        val reason = when {
                            code == 401 || code == 403 -> MetadataOutcome.Unauthorized
                            code == 429 -> MetadataOutcome.Limited
                            code != null && code in 500..599 -> MetadataOutcome.Unavailable
                            code != null || error is IllegalArgumentException || error is IllegalStateException ->
                                MetadataOutcome.Invalid
                            else -> MetadataOutcome.Network
                        }
                        ContentDiagnostics.metadata(readTimer, reason)
                        if (reason == MetadataOutcome.Limited || reason == MetadataOutcome.Unavailable ||
                            reason == MetadataOutcome.Network
                        ) {
                            interrupted += source.instanceKey()
                            pauseMs = maxOf(pauseMs, (error as? AddonPause)?.waitMs ?: 0L)
                        }
                        null
                    }
                    if (owner != playbackOwner()) throw CancellationException("Profile changed")
                    if (source !in findMetaManifests(AddonRepository.uiState.value, type, lookup)) return@mergeSources null
                    if (meta != null && needsDetails(type, meta)) incomplete += source.instanceKey()
                    if (!background && !hasPreview && meta != null && needsDetails(type, meta)) {
                        withContext(Dispatchers.Main) { onPreview(meta) }
                        hasPreview = true
                    }
                    meta
                }
            }
            if (owner != playbackOwner()) throw CancellationException("Profile changed")
            if (best != null && !needsDetails(type, best)) break
            best?.let(onPreview)
            val next = withTimeoutOrNull(2_000L - started.elapsedNow().inWholeMilliseconds) {
                AddonRepository.uiState.first { state ->
                    !state.hasPendingEnabledAddonManifests() ||
                        findMetaManifests(state, type, lookup).any { it.instanceKey() !in attempted }
                }
            } ?: break
            ready = findMetaManifests(next, type, lookup).filter { it.instanceKey() !in attempted }
            if (ready.isEmpty()) break
        }
        if (attempted.isEmpty()) ContentDiagnostics.metadata(timer, MetadataOutcome.NoProvider)
        fun snapshot() = Coverage(
            lookup, owner, attempted, interrupted, incomplete, TimeSource.Monotonic.markNow(), pauseMs,
        )
        val meta = best ?: tryFetchTmdbFallbackMeta(type, id) ?: run {
            onMissing(snapshot())
            return null
        }
        if (owner != playbackOwner()) throw CancellationException("Profile changed")
        val partial = needsDetails(type, meta)
        val outcome = when {
            partial -> MetadataOutcome.Partial
            coverage != null || attempted.size > 1 -> MetadataOutcome.Recovered
            else -> MetadataOutcome.Complete
        }
        ContentDiagnostics.metadata(timer, outcome, meta.videos.count { it.season != null || it.episode != null })
        return CachedMetaEntry(
            baseMeta = meta,
            lookupId = if (best == null) id else lookup,
            coverage = if (partial) snapshot() else null,
        )
    }

    private fun loadServerMeta(requestKey: String, ref: ServerItemRef) {
        if (_uiState.value.isLoading && activeRequestKey == requestKey) return
        activeRequestKey = requestKey
        _uiState.value = MetaDetailsUiState(
            isLoading = true,
            meta = cached(requestKey)?.baseMeta,
        )
        activeLoad = scope.launch {
            val result = runCatching { ServerCatalog.details(ref) }
            if (activeRequestKey != requestKey) return@launch
            result.fold(
                onSuccess = { details ->
                    val meta = details.meta
                    ServerUserStateProjection.apply(details)
                    store(requestKey, CachedMetaEntry(baseMeta = meta))
                    _uiState.value = MetaDetailsUiState(meta = meta)
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    log.w { "Server details failed: ${error.serverFailure()}" }
                    val cached = cached(requestKey)?.baseMeta
                    _uiState.value = MetaDetailsUiState(
                        meta = cached,
                        errorMessage = if (cached == null) getString(error.serverFailure().message()) else null,
                    )
                    if (cached == null) activeRequestKey = null
                },
            )
        }
    }

    private const val FETCH_TIMEOUT_MS = 5_000L
    private const val ADDON_META_TIMEOUT_MS = 10_000L
    private const val METADATA_PROVIDER_READY_TIMEOUT_MS = 10_000L
    private const val TMDB_ENRICH_TIMEOUT_MS = 5_000L
    private const val MDBLIST_ENRICH_TIMEOUT_MS = 5_000L

    private suspend fun tryFetchMeta(
        manifest: AddonManifest,
        type: String,
        id: String,
        extendVisible: Boolean = false,
    ): MetaDetails? {
        val url = buildAddonResourceUrl(manifest.transportUrl, "meta", type, id)
        TmdbSettingsRepository.ensureLoaded()
        val payload = withTimeoutOrNull(if (extendVisible) 15_000L else ADDON_META_TIMEOUT_MS) {
            fetchAddonResponseText(url)
        } ?: return null
        val result = MetaDetailsParser.parse(payload)
        return withTimeoutOrNull(TMDB_ENRICH_TIMEOUT_MS) {
            TmdbMetadataService.enrichMeta(
                meta = result,
                fallbackItemId = id,
                settings = TmdbSettingsRepository.snapshot(),
            )
        } ?: result
    }

    private suspend fun findReadyMetaManifests(type: String, id: String): List<AddonManifest> {
        AddonRepository.initialize()

        findMetaManifests(AddonRepository.uiState.value, type, id).takeIf { it.isNotEmpty() }?.let { return it }

        if (!AddonRepository.uiState.value.hasPendingEnabledAddonManifests()) {
            return emptyList()
        }

        val readyState = withTimeoutOrNull(METADATA_PROVIDER_READY_TIMEOUT_MS) {
            AddonRepository.uiState.first { state ->
                findMetaManifests(state, type, id).isNotEmpty() ||
                    !state.hasPendingEnabledAddonManifests()
            }
        } ?: AddonRepository.uiState.value

        return findMetaManifests(readyState, type, id)
    }

    private fun findMetaManifests(state: com.nuvio.app.features.addons.AddonsUiState, type: String, id: String): List<AddonManifest> =
        state.addons
            .enabledAddons()
            .mapNotNull { it.manifest }
            .filter { manifest -> manifest.supportsResource("meta", type, id) }

    private fun com.nuvio.app.features.addons.AddonsUiState.hasPendingEnabledAddonManifests(): Boolean =
        addons.enabledAddons().any { addon -> addon.manifest == null && addon.isRefreshing }

    private suspend fun resolveMetaLookupId(itemId: String, itemType: String): String {
        val tmdbId = itemId
            .takeIf { it.startsWith("tmdb:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.substringBefore(':')
            ?.toIntOrNull()
            ?: return itemId

        return withTimeoutOrNull(FETCH_TIMEOUT_MS) {
            TmdbService.tmdbToImdb(tmdbId = tmdbId, mediaType = itemType)
        }
            ?.takeIf { it.isNotBlank() }
            ?: itemId
    }

    private suspend fun tryFetchTmdbFallbackMeta(type: String, id: String): MetaDetails? =
        withTimeoutOrNull(TMDB_ENRICH_TIMEOUT_MS) {
            TmdbMetadataService.fetchStandaloneMeta(
                type = type,
                id = id,
                settings = TmdbSettingsRepository.snapshot(),
            )
        }

    private suspend fun publishLoadedMeta(
        requestKey: String,
        cachedEntry: CachedMetaEntry,
        fallbackItemId: String,
        fallbackItemType: String,
        mdbListSettings: com.nuvio.app.features.mdblist.MdbListSettings,
        metaScreenSettingsFingerprint: String,
    ) {
        val meta = cachedEntry.baseMeta
        store(requestKey, cachedEntry)

        if (!shouldEnrichForMetaScreen(meta, fallbackItemId, mdbListSettings)) {
            _uiState.value = MetaDetailsUiState(meta = meta.withUnreleasedFilter())
            activeRequestKey = requestKey
            return
        }

        _uiState.value = MetaDetailsUiState(
            isLoading = true,
            meta = meta,
        )
        val enrichedMeta = withContext(Dispatchers.Default) {
            enrichForMetaScreen(
                meta = meta,
                fallbackItemId = fallbackItemId,
                fallbackItemType = fallbackItemType,
                settings = mdbListSettings,
            )
        }
        store(requestKey, cachedEntry.copy(
            metaScreenMeta = enrichedMeta,
            metaScreenSettingsFingerprint = metaScreenSettingsFingerprint,
        ))
        _uiState.value = MetaDetailsUiState(meta = enrichedMeta.withUnreleasedFilter())
        activeRequestKey = requestKey
    }

    private suspend fun enrichForMetaScreen(
        meta: MetaDetails,
        fallbackItemId: String,
        fallbackItemType: String,
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
    ): MetaDetails {
        val mdbListEnrichedMeta = withTimeoutOrNull(MDBLIST_ENRICH_TIMEOUT_MS) {
            MdbListMetadataService.enrichMeta(
                meta = meta,
                fallbackItemId = fallbackItemId,
                settings = settings,
            )
        } ?: meta
        return applyMoreLikeThisSource(
            meta = mdbListEnrichedMeta,
            fallbackItemId = fallbackItemId,
            fallbackItemType = fallbackItemType,
        )
    }

    private suspend fun applyMoreLikeThisSource(
        meta: MetaDetails,
        fallbackItemId: String,
        fallbackItemType: String,
    ): MetaDetails {
        TrackingSettingsRepository.ensureLoaded()
        TraktAuthRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()

        val trackingSettings = TrackingSettingsRepository.uiState.value
        val isTraktAuthenticated = TraktAuthRepository.uiState.value.mode == TraktConnectionMode.CONNECTED

        // Simkl source
        if (shouldUseSimklMoreLikeThis(trackingSettings.moreLikeThisSource) &&
            supportsMoreLikeThis(meta, fallbackItemType)
        ) {
            val items = runCatching {
                com.nuvio.app.features.simkl.SimklRelatedRepository.getRelated(
                    meta = meta,
                    fallbackItemId = fallbackItemId,
                    fallbackItemType = fallbackItemType,
                )
            }.onFailure { error ->
                log.w { "Failed to load Simkl related titles" }
            }.getOrDefault(emptyList())

            return meta.copy(
                moreLikeThis = items,
                moreLikeThisSource = MoreLikeThisSource.SIMKL.takeIf { items.isNotEmpty() },
            )
        }

        // Trakt source
        val shouldUseTrakt = shouldUseTraktMoreLikeThis(
            isAuthenticated = isTraktAuthenticated,
            source = trackingSettings.moreLikeThisSource,
        ) && supportsMoreLikeThis(meta, fallbackItemType)

        if (shouldUseTrakt) {
            val items = runCatching {
                TraktRelatedRepository.getRelated(
                    meta = meta,
                    fallbackItemId = fallbackItemId,
                    fallbackItemType = fallbackItemType,
                )
            }.onFailure { error ->
                log.w { "Failed to load Trakt related titles" }
            }.getOrDefault(emptyList())

            return meta.copy(
                moreLikeThis = items,
                moreLikeThisSource = MoreLikeThisSource.TRAKT.takeIf { items.isNotEmpty() },
            )
        }

        val tmdbSettings = TmdbSettingsRepository.snapshot()
        if (!tmdbSettings.enabled || !tmdbSettings.useMoreLikeThis) {
            return meta.copy(moreLikeThis = emptyList(), moreLikeThisSource = null)
        }

        return meta.copy(
            moreLikeThisSource = MoreLikeThisSource.TMDB.takeIf { meta.moreLikeThis.isNotEmpty() },
        )
    }

    private fun shouldFetchMdbListOnMetaScreen(
        meta: MetaDetails,
        fallbackItemId: String,
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
    ): Boolean = MdbListMetadataService.shouldFetchForMeta(
        meta = meta,
        fallbackItemId = fallbackItemId,
        settings = settings,
    )

    private fun shouldEnrichForMetaScreen(
        meta: MetaDetails,
        fallbackItemId: String,
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
    ): Boolean {
        if (shouldFetchMdbListOnMetaScreen(meta, fallbackItemId, settings)) return true
        return shouldApplyMoreLikeThisSource(meta)
    }

    private fun shouldApplyMoreLikeThisSource(meta: MetaDetails): Boolean {
        TrackingSettingsRepository.ensureLoaded()
        TraktAuthRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()

        val trackingSettings = TrackingSettingsRepository.uiState.value
        val isTraktAuthenticated = TraktAuthRepository.uiState.value.mode == TraktConnectionMode.CONNECTED
        val tmdbSettings = TmdbSettingsRepository.snapshot()
        return shouldUseTraktMoreLikeThis(
            isAuthenticated = isTraktAuthenticated,
            source = trackingSettings.moreLikeThisSource,
        ) || !tmdbSettings.enabled || !tmdbSettings.useMoreLikeThis || meta.moreLikeThisSource == null && meta.moreLikeThis.isNotEmpty()
    }

    private fun buildMetaScreenSettingsFingerprint(
        settings: com.nuvio.app.features.mdblist.MdbListSettings,
    ): String {
        TrackingSettingsRepository.ensureLoaded()
        TraktAuthRepository.ensureLoaded()
        TmdbSettingsRepository.ensureLoaded()
        val providers = settings.enabledProvidersInPriorityOrder().joinToString(",")
        val trackingSettings = TrackingSettingsRepository.uiState.value
        val traktAuthMode = TraktAuthRepository.uiState.value.mode
        val tmdbSettings = TmdbSettingsRepository.snapshot()
        return buildString {
            append("${settings.enabled}:${settings.apiKey.trim()}:$providers")
            append("|mdblist_account=${settings.accountScope.takeUnless { settings.hasApiKey }}")
            append("|more_like=${trackingSettings.moreLikeThisSource}:$traktAuthMode")
            append("|tmdb=${tmdbSettings.enabled}:${tmdbSettings.useMoreLikeThis}:${tmdbSettings.language}")
        }
    }

    private fun supportsMoreLikeThis(meta: MetaDetails, fallbackItemType: String): Boolean =
        normalizeMoreLikeThisType(meta.type) != null || normalizeMoreLikeThisType(fallbackItemType) != null

    private fun shouldUseSimklMoreLikeThis(source: MoreLikeThisSourcePreference): Boolean {
        if (source != MoreLikeThisSourcePreference.SIMKL) return false
        com.nuvio.app.features.simkl.SimklAuthRepository.ensureLoaded()
        return com.nuvio.app.features.simkl.SimklAuthRepository.isAuthenticated.value
    }

    internal suspend fun <T> resolveMetaFromManifests(
        requestedType: String,
        manifests: List<T>,
        fetchMeta: suspend (T) -> MetaDetails?,
    ): MetaDetails? = mergeSources(requestedType, manifests, null, fetchMeta)

    private suspend fun <T> mergeSources(
        requestedType: String,
        manifests: List<T>,
        initial: MetaDetails?,
        fetchMeta: suspend (T) -> MetaDetails?,
    ): MetaDetails? {
        val isSeries = normalizeMoreLikeThisType(requestedType) == "series"
        var preferred: MetaDetails? = initial
        for (manifest in manifests) {
            val meta = fetchMeta(manifest) ?: continue
            if (!isSeries) {
                if (needsDetails(requestedType, meta)) {
                    if (preferred == null) preferred = meta
                    continue
                }
                val first = preferred ?: return meta
                return meta.copy(id = first.id, type = first.type, name = first.name.ifBlank { meta.name })
            }
            val series = if (meta.type == "series") meta else meta.copy(type = "series")
            if (series.groupedEpisodesForDisplay().isEmpty()) {
                if (preferred == null) preferred = meta
                continue
            }
            val first = preferred ?: return series
            return first.copy(
                type = "series",
                name = first.name.ifBlank { series.name },
                poster = first.poster?.takeIf { it.isNotBlank() } ?: series.poster,
                background = first.background?.takeIf { it.isNotBlank() } ?: series.background,
                logo = first.logo?.takeIf { it.isNotBlank() } ?: series.logo,
                description = first.description?.takeIf { it.isNotBlank() } ?: series.description,
                imdbId = first.imdbId?.takeIf { it.isNotBlank() } ?: series.imdbId,
                defaultVideoId = first.defaultVideoId?.takeIf { it.isNotBlank() } ?: series.defaultVideoId,
                videos = series.videos,
                seasonPosters = series.seasonPosters + first.seasonPosters,
                hasScheduledVideos = first.hasScheduledVideos || series.hasScheduledVideos,
            )
        }
        return preferred
    }

    private fun normalizeMoreLikeThisType(value: String?): String? =
        when (value?.trim()?.lowercase()) {
            "movie", "film" -> "movie"
            "series", "show", "tv", "tvshow" -> "series"
            else -> null
        }

    private fun MetaDetails.withUnreleasedFilter(): MetaDetails {
        val posterPattern = com.nuvio.app.core.poster.CustomPosterUrlRepository.let {
            it.ensureLoaded()
            it.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.DETAILS)
        }
        val base = withCustomPosterUrls(posterPattern)
        if (!HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent) return base
        val todayIsoDate = CurrentDateProvider.todayIsoDate()
        val releasedMoreLikeThis = base.moreLikeThis.filterReleasedItems(todayIsoDate)
        return base.copy(
            moreLikeThis = releasedMoreLikeThis,
            moreLikeThisSource = base.moreLikeThisSource.takeIf { releasedMoreLikeThis.isNotEmpty() },
            collectionItems = base.collectionItems.filterReleasedItems(todayIsoDate),
        )
    }

   
    fun findEmbeddedStreams(videoId: String): List<com.nuvio.app.features.streams.StreamItem> {
        val meta = _uiState.value.meta ?: return emptyList()
        val videosWithStreams = meta.videos.filter { it.streams.isNotEmpty() }
        if (videosWithStreams.isEmpty()) return emptyList()

        val directMatch = videosWithStreams.firstOrNull { it.id == videoId }
        if (directMatch != null) return directMatch.streams

        val parts = videoId.split(":")
        if (parts.size >= 3) {
            val season = parts[parts.size - 2].toIntOrNull()
            val episode = parts[parts.size - 1].toIntOrNull()
            if (season != null && episode != null) {
                val episodeMatch = videosWithStreams.firstOrNull { it.season == season && it.episode == episode }
                if (episodeMatch != null) return episodeMatch.streams
            }
        }

        val prefixMatch = videosWithStreams.firstOrNull { it.id.startsWith("$videoId:") }
        if (prefixMatch != null) return prefixMatch.streams

        if (videoId == meta.id && videosWithStreams.size == 1) {
            return videosWithStreams.first().streams
        }

        if (videoId == meta.id && videosWithStreams.isNotEmpty()) {
            return videosWithStreams.flatMap { it.streams }
        }

        return emptyList()
    }
}
