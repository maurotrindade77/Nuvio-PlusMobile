package com.nuvio.app.features.home

import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.invalidateInstalledReads
import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.addons.canBeRequestedWith
import com.nuvio.app.features.addons.requiredGenreDefault
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.poster.reapplyCustomPosterUrls
import com.nuvio.app.core.poster.withCustomPosterUrls
import com.nuvio.app.features.collection.Collection
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.collection.CollectionSource
import com.nuvio.app.features.collection.TmdbCollectionSourceResolver
import com.nuvio.app.features.collection.catalogRouteKey
import com.nuvio.app.features.collection.findCollectionCatalog
import com.nuvio.app.features.servers.ServerCatalog
import com.nuvio.app.features.trakt.TraktPublicListSourceResolver
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.core.sync.ContentDiagnostics
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineStart
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.random.Random

object HomeRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    // All mutations, including results from the workers, are serialized here. Network
    // and parsing stay outside this lock. A job's identity fences profile changes.
    private val lock = SynchronizedObject()
    private val jobs = mutableMapOf<String, Job>()
    private val queuedAt = mutableMapOf<String, ContentDiagnostics.Timer>()
    private var wakeup: Job? = null
    private var visibleKeys = emptySet<String>()
    private val attempted = mutableMapOf<String, TimeMark>()
    private val failures = mutableMapOf<String, String?>()
    private val demanded = mutableSetOf<String>()
    private val forceKeys = mutableSetOf<String>()
    private val cachedSections = mutableMapOf<String, HomeCatalogSection>()
    private var currentRequestKey: String? = null
    private var currentDefinitions: List<HomeCatalogDefinition> = emptyList()
    private var currentAddons: List<ManagedAddon> = emptyList()
    private var pendingKeys = emptySet<String>()
    private var cachedCollectionHeroItems: List<MetaPreview> = emptyList()
    private var collectionHeroJob: Job? = null
    private var collectionHeroRequestKey: String? = null
    private var lastPublishedCatalogHeroEmpty = true
    private var lastErrorMessage: String? = null
    private var measurement: HomeMeasurement? = null
    private var forceHeroRefresh = false

    private class HomeMeasurement(val reused: Int) {
        val timer = ContentDiagnostics.start()
        var firstRowMs: Long? = null
        var reads = 0
        var failures = 0
    }

    fun refresh(
        addons: List<ManagedAddon>,
        force: Boolean = false,
        definitions: List<HomeCatalogDefinition>? = null,
    ) {
        val enabled = addons.enabledAddons()
        val requests = definitions ?: buildHomeCatalogDefinitions(enabled)
        synchronized(lock) {
            val previouslyRefreshing = currentAddons.filter { it.isRefreshing && it.manifest != null }.map { it.manifestUrl }.toSet()
            val refreshed = enabled.filter {
                it.manifestUrl in previouslyRefreshing && !it.isRefreshing && it.errorMessage == null
            }.mapTo(mutableSetOf()) { it.manifestUrl }
            currentAddons = enabled
            currentDefinitions = requests
            currentRequestKey = requests.joinToString("|", transform = HomeCatalogDefinition::cacheKey)
            val keys = requests.mapTo(mutableSetOf()) { it.cacheKey }
            cachedSections.keys.retainAll(keys)
            attempted.keys.retainAll(keys)
            failures.keys.retainAll(keys)
            demanded.retainAll(keys)
            forceKeys.retainAll(keys)
            requests.filter { force || it.manifestUrl in refreshed }.forEach {
                if (it.cacheKey !in jobs) forceKeys.add(it.cacheKey)
            }
            forceHeroRefresh = forceHeroRefresh || force
            markStaleRows()
            schedule()
        }
    }

    /** Triggered on returning to Home. A resume never reloads fresh rows. */
    internal fun refreshIfStale() = synchronized(lock) {
        if (markStaleRows()) schedule()
    }

    // A viewport change only changes the priority of work already requested.
    internal fun visibleCatalogs(keys: Set<String>) = synchronized(lock) {
        if (visibleKeys != keys) {
            visibleKeys = keys
            if (queuedAt.isNotEmpty()) schedule()
        }
    }

    internal fun requestCatalog(key: String) = synchronized(lock) {
        val definition = currentDefinitions.firstOrNull { it.key == key } ?: return@synchronized
        if (key in pendingKeys && demanded.add(definition.cacheKey)) schedule()
    }

    // Check expiry on an external trigger, never in a completion callback. Otherwise
    // slow batches could keep rescheduling their own failed requests indefinitely.
    private fun markStaleRows(): Boolean {
        var changed = false
        for ((key, mark) in attempted) {
            if (key !in jobs && isHomeCatalogStale(mark.elapsedNow().inWholeMilliseconds, key in failures)) {
                if (forceKeys.add(key)) changed = true
            }
        }
        return changed
    }

    private fun schedule() {
        val snapshot = HomeCatalogSettingsRepository.snapshot()
        val ordered = currentDefinitions.sortedBy { snapshot.preferences[it.key]?.order ?: Int.MAX_VALUE }
        val visible = ordered.filter { snapshot.preferences[it.key]?.enabled != false }
        val hero = ordered.filter { snapshot.heroEnabled && snapshot.preferences[it.key]?.heroSourceEnabled != false }
        val eligible = (visible + hero).mapTo(mutableSetOf()) { it.cacheKey }
        for (key in jobs.keys.toList()) {
            if (key !in eligible) jobs.remove(key)?.cancel()
        }
        demanded.retainAll(eligible)
        val initial = visible.take(INITIAL_ROWS) + hero
        val wanted = (initial + ordered.filter {
            it.cacheKey in eligible && (it.cacheKey in demanded || it.cacheKey in attempted)
        }).distinctBy { it.cacheKey }
        val queue = wanted.filter { definition ->
            val key = definition.cacheKey
            key !in jobs && (key !in attempted || key in forceKeys)
        }
            .sortedByDescending { it.key in visibleKeys }
        pendingKeys = visible.filter { it.cacheKey !in attempted || it.cacheKey in forceKeys }
            .mapTo(mutableSetOf()) { it.key }
        if (queue.isNotEmpty() && measurement == null) {
            measurement = HomeMeasurement(wanted.count { it.cacheKey in cachedSections && it !in queue })
        }
        // Leave slots free for other origins when a network window is full. This
        // hint is bounded to one window. Only the HTTP interceptor grants permits.
        wakeup?.cancel()
        wakeup = null
        queuedAt.keys.retainAll(queue.mapTo(mutableSetOf()) { it.cacheKey })
        queue.forEach { queuedAt.getOrPut(it.cacheKey) { ContentDiagnostics.start() } }
        var nextWake = Long.MAX_VALUE
        val hints = mutableMapOf<String, CatalogWindow>()
        for (definition in queue) {
            if (jobs.size >= MAX_CATALOG_READS) break
            val timer = queuedAt.getValue(definition.cacheKey)
            val window = if (definition.serverConnectionId == null) {
                hints.getOrPut(definition.manifestUrl) { catalogWindow(definition.manifestUrl) }
            } else CatalogWindow()
            val remaining = minOf(window.waitMs, 1_000L - timer.elapsedMs())
            if (remaining > 0L) {
                nextWake = minOf(nextWake, remaining)
                continue
            }
            queuedAt.remove(definition.cacheKey)
            window.origin?.let { ContentDiagnostics.queue(timer, it, timer.elapsedMs(), transport = false) }
            val key = definition.cacheKey
            val revalidate = forceKeys.remove(key) || key in attempted
            measurement?.let { it.reads++ }
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val worker = coroutineContext[Job]
                val result = runCatching { definition.toSection(forceRefresh = revalidate) }
                synchronized(lock) {
                    if (jobs[key] !== worker) return@synchronized
                    jobs.remove(key)
                    attempted[key] = TimeSource.Monotonic.markNow()
                    result.fold(
                        onSuccess = { section ->
                            failures.remove(key)
                            cachedSections[key] = section
                        },
                        onFailure = {
                            // Keep the previous section on a failed revalidation.
                            failures[key] = it.message
                            measurement?.let { sample -> sample.failures++ }
                        },
                    )
                    schedule()
                }
            }
            jobs[key] = job
            job.start()
        }

        if (nextWake != Long.MAX_VALUE && jobs.size < MAX_CATALOG_READS) {
            val alarm = scope.launch(start = CoroutineStart.LAZY) {
                delay(nextWake)
                val worker = coroutineContext[Job]
                synchronized(lock) {
                    if (wakeup === worker) {
                        wakeup = null
                        schedule()
                    }
                }
            }
            wakeup = alarm
            alarm.start()
        }

        lastErrorMessage = failures.entries.firstOrNull { it.key in eligible }?.value
        val loading = jobs.isNotEmpty() || wakeup != null
        val canExpand = !loading && pendingKeys.isNotEmpty()
        publishCurrentState(
            isLoading = loading || (canExpand && _uiState.value.sections.isEmpty()),
            requestKey = currentRequestKey,
            heroSourcesResolved = _uiState.value.heroItems.isEmpty() ||
                hero.none { it.cacheKey in jobs || it in queue },
        )
        measurement?.let {
            if (it.firstRowMs == null && _uiState.value.sections.isNotEmpty()) it.firstRowMs = it.timer.elapsedMs()
        }
        if (loading) return
        // Empty or broken initial sources must not strand the list before it can scroll.
        if (_uiState.value.sections.isEmpty()) {
            val more = visible.filter { it.key in pendingKeys && it.cacheKey !in demanded }.take(INITIAL_ROWS)
            if (more.isNotEmpty()) {
                more.mapTo(demanded) { it.cacheKey }
                schedule()
                return
            }
        }
        if (_uiState.value.isLoading) _uiState.update { it.copy(isLoading = false) }
        measurement?.let { ContentDiagnostics.home(it.timer, it.firstRowMs, it.reads, it.reused, it.failures) }
        measurement = null
        ensureCollectionHeroFallback(
            addons = currentAddons,
            forceRefresh = forceHeroRefresh,
            refreshSources = forceHeroRefresh,
            requestKey = currentRequestKey,
        )
        forceHeroRefresh = false
    }

    fun applyCurrentSettings() = synchronized(lock) {
        if (currentRequestKey == null) currentAddons = AddonRepository.uiState.value.addons.enabledAddons()
        schedule()
    }

    fun clear() = synchronized(lock) {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        wakeup?.cancel()
        wakeup = null
        queuedAt.clear()
        visibleKeys = emptySet()
        cachedSections.clear()
        attempted.clear()
        demanded.clear()
        failures.clear()
        forceKeys.clear()
        pendingKeys = emptySet()
        currentRequestKey = null
        currentDefinitions = emptyList()
        currentAddons = emptyList()
        measurement = null
        forceHeroRefresh = false
        ContentDiagnostics.clear()
        cachedCollectionHeroItems = emptyList()
        collectionHeroJob?.cancel()
        invalidateInstalledReads()
        collectionHeroJob = null
        collectionHeroRequestKey = null
        lastPublishedCatalogHeroEmpty = true
        lastErrorMessage = null
        _uiState.value = HomeUiState()
    }

    private fun publishCurrentState(
        isLoading: Boolean,
        requestKey: String?,
        heroSourcesResolved: Boolean = !isLoading,
    ) {
        val snapshot = HomeCatalogSettingsRepository.snapshot()
        val preferences = snapshot.preferences
        val todayIsoDate = if (snapshot.hideUnreleasedContent) CurrentDateProvider.todayIsoDate() else null
        CustomPosterUrlRepository.ensureLoaded()
        val posterPattern = CustomPosterUrlRepository.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.HOME)
        fun HomeCatalogSection.withReleaseFilter(): HomeCatalogSection =
            if (todayIsoDate == null) this else filterReleasedItems(todayIsoDate)
        fun HomeCatalogSection.withPosterOverlay(): HomeCatalogSection =
            copy(items = items.reapplyCustomPosterUrls(posterPattern))

        val sections = currentDefinitions
            .sortedBy { definition -> preferences[definition.key]?.order ?: Int.MAX_VALUE }
            .mapNotNull { definition ->
                val preference = preferences[definition.key]
                if (preference?.enabled == false) return@mapNotNull null

                val section = cachedSections[definition.cacheKey]
                    ?.withPosterOverlay()
                    ?.withReleaseFilter()
                    ?: return@mapNotNull null
                if (section.items.isEmpty()) return@mapNotNull null
                val customTitle = preference?.customTitle.orEmpty()
                section.copy(
                    title = customTitle.ifBlank { definition.titleFor(snapshot.showCatalogType) },
                )
            }

        if (snapshot.heroEnabled && !heroSourcesResolved) {
            _uiState.value = HomeUiState(
                isLoading = isLoading,
                heroItems = _uiState.value.heroItems,
                sections = sections,
                pendingCatalogKeys = pendingKeys,
                errorMessage = if (sections.isEmpty()) lastErrorMessage else null,
            )
            return
        }

        val catalogHeroItems = if (snapshot.heroEnabled) {
            val heroRandom = Random((requestKey?.hashCode() ?: 0).absoluteValue + 1)
            currentDefinitions
                .filter { definition -> preferences[definition.key]?.heroSourceEnabled != false }
                .mapNotNull { definition -> cachedSections[definition.cacheKey] }
                .map { section -> section.withPosterOverlay().withReleaseFilter() }
                .flatMap { section -> section.items }
                .distinctBy { item -> "${item.type}:${item.id}" }
                .shuffled(heroRandom)
                .take(HOME_HERO_ITEM_LIMIT)
        } else {
            emptyList()
        }
        lastPublishedCatalogHeroEmpty = snapshot.heroEnabled && catalogHeroItems.isEmpty()
        val heroItems = if (snapshot.heroEnabled) {
            catalogHeroItems.ifEmpty { cachedCollectionHeroItems }
        } else {
            emptyList()
        }

        _uiState.value = HomeUiState(
            isLoading = isLoading,
            heroItems = heroItems,
            sections = sections,
            pendingCatalogKeys = pendingKeys,
            errorMessage = if (sections.isEmpty()) lastErrorMessage else null,
        )
    }

    private suspend fun HomeCatalogDefinition.toSection(forceRefresh: Boolean): HomeCatalogSection {
        serverConnectionId?.let { connectionId -> return toServerSection(connectionId) }
        CustomPosterUrlRepository.ensureLoaded()
        val pattern = CustomPosterUrlRepository.patternForScreen(com.nuvio.app.core.poster.CustomPosterScreen.HOME)
        val page = fetchCatalogPage(
            manifestUrl = manifestUrl,
            type = type,
            catalogId = catalogId,
            genre = genre,
            maxItems = HOME_CATALOG_PREVIEW_FETCH_LIMIT,
            forceRefresh = forceRefresh,
        )
        val items = if (pattern.isNotBlank()) {
            page.items.withCustomPosterUrls(pattern)
        } else {
            page.items
        }
        if (items.isEmpty()) {
            return HomeCatalogSection(
                key = key,
                title = defaultTitle,
                subtitle = addonName,
                addonName = addonName,
                target = CatalogTarget.Addon(
                    manifestUrl = manifestUrl,
                    contentType = type,
                    catalogId = catalogId,
                    genre = genre,
                    supportsPagination = supportsPagination,
                ),
                items = emptyList(),
                availableItemCount = 0,
                hasMore = false,
            )
        }

        return HomeCatalogSection(
            key = key,
            title = defaultTitle,
            subtitle = addonName,
            addonName = addonName,
            target = CatalogTarget.Addon(
                manifestUrl = manifestUrl,
                contentType = type,
                catalogId = catalogId,
                genre = genre,
                supportsPagination = supportsPagination,
            ),
            items = items,
            availableItemCount = page.rawItemCount,
            hasMore = supportsPagination && page.nextSkip != null,
        )
    }

    private suspend fun HomeCatalogDefinition.toServerSection(connectionId: String): HomeCatalogSection {
        val target = CatalogTarget.Server(connectionId, catalogId, type)
        val page = ServerCatalog.page(target, skip = 0, limit = HOME_CATALOG_PREVIEW_FETCH_LIMIT)
        return HomeCatalogSection(
            key = key,
            title = defaultTitle,
            subtitle = addonName,
            addonName = addonName,
            target = target,
            items = page.items,
            availableItemCount = page.rawItemCount,
            hasMore = page.nextSkip != null,
        )
    }

    private fun ensureCollectionHeroFallback(
        addons: List<ManagedAddon>,
        forceRefresh: Boolean,
        refreshSources: Boolean,
        requestKey: String?,
    ) {
        if (!lastPublishedCatalogHeroEmpty) {
            collectionHeroJob?.cancel()
            collectionHeroJob = null
            collectionHeroRequestKey = null
            return
        }
        val snapshot = HomeCatalogSettingsRepository.snapshot()
        if (!snapshot.heroEnabled) return
        val collections = enabledCollectionsForHero(snapshot)
        if (collections.isEmpty()) {
            collectionHeroJob?.cancel()
            collectionHeroJob = null
            if (cachedCollectionHeroItems.isNotEmpty()) {
                cachedCollectionHeroItems = emptyList()
                publishCurrentState(isLoading = _uiState.value.isLoading, requestKey = requestKey)
            }
            collectionHeroRequestKey = null
            return
        }

        val nextRequestKey = collectionHeroRequestKey(
            collections = collections,
            addons = addons,
            snapshot = snapshot,
            requestKey = requestKey,
        )
        if (!refreshSources && collectionHeroRequestKey == nextRequestKey) return

        collectionHeroJob?.cancel()
        collectionHeroRequestKey = nextRequestKey
        cachedCollectionHeroItems = emptyList()
        publishCurrentState(
            isLoading = _uiState.value.isLoading,
            requestKey = requestKey,
        )

        collectionHeroJob = scope.launch(start = CoroutineStart.LAZY) {
            val sources = collectionHeroSources(collections)
            val sourceResults = sources.map { source ->
                async {
                    runCatching {
                        source.resolveCollectionHeroItems(
                            addons = addons,
                            forceRefresh = forceRefresh,
                        )
                    }.getOrDefault(emptyList())
                }
            }.awaitAll()
            val random = Random((nextRequestKey.hashCode()).absoluteValue + 7)
            val items = roundRobinCollectionHeroItems(sourceResults)
                .distinctBy { item -> item.stableKey() }
                .shuffled(random)
                .take(HOME_HERO_ITEM_LIMIT)
            val worker = coroutineContext[Job]
            synchronized(lock) {
                if (collectionHeroJob !== worker || currentRequestKey != requestKey) return@synchronized
                cachedCollectionHeroItems = items
                publishCurrentState(isLoading = _uiState.value.isLoading, requestKey = requestKey)
            }
        }
        collectionHeroJob?.start()
    }

    private fun enabledCollectionsForHero(snapshot: HomeCatalogSettingsSnapshot): List<Collection> {
        val preferences = snapshot.preferences
        return CollectionRepository.collections.value
            .filter { collection ->
                collection.folders.isNotEmpty() &&
                    preferences["collection_${collection.id}"]?.enabled != false
            }
            .sortedBy { collection ->
                preferences["collection_${collection.id}"]?.order ?: Int.MAX_VALUE
            }
    }

    private fun collectionHeroSources(collections: List<Collection>): List<CollectionSource> =
        collections
            .flatMap { collection -> collection.folders }
            .flatMap { folder -> folder.resolvedSources }
            .take(HOME_COLLECTION_HERO_SOURCE_LIMIT)

    private suspend fun CollectionSource.resolveCollectionHeroItems(
        addons: List<ManagedAddon>,
        forceRefresh: Boolean,
    ): List<MetaPreview> {
        val page = when {
            isTmdb -> TmdbCollectionSourceResolver.resolve(source = this, page = 1)
            isTrakt -> TraktPublicListSourceResolver.resolve(source = this, page = 1)
            else -> {
                val catalogSource = addonCatalogSource() ?: return emptyList()
                val resolvedCatalog = addons.findCollectionCatalog(catalogSource) ?: return emptyList()
                val genre = catalogSource.genre?.takeIf { it.isNotBlank() }
                    ?: resolvedCatalog.catalog.requiredGenreDefault()
                if (!resolvedCatalog.catalog.canBeRequestedWith(genre)) return emptyList()
                fetchCatalogPage(
                    manifestUrl = resolvedCatalog.addon.manifestUrl,
                    type = catalogSource.type,
                    catalogId = catalogSource.catalogId,
                    genre = genre,
                    maxItems = HOME_COLLECTION_HERO_SOURCE_ITEM_LIMIT,
                    forceRefresh = forceRefresh,
                )
            }
        }
        val items = page.items
        return if (HomeCatalogSettingsRepository.snapshot().hideUnreleasedContent) {
            items.filterReleasedItems(CurrentDateProvider.todayIsoDate())
        } else {
            items
        }
    }

    private fun roundRobinCollectionHeroItems(sourceResults: List<List<MetaPreview>>): List<MetaPreview> {
        val iterators = sourceResults.filter { it.isNotEmpty() }.map { it.iterator() }
        if (iterators.isEmpty()) return emptyList()
        val merged = mutableListOf<MetaPreview>()
        var hasMore = true
        while (hasMore && merged.size < HOME_COLLECTION_HERO_SOURCE_LIMIT * HOME_COLLECTION_HERO_SOURCE_ITEM_LIMIT) {
            hasMore = false
            iterators.forEach { iterator ->
                if (iterator.hasNext()) {
                    merged.add(iterator.next())
                    hasMore = true
                }
            }
        }
        return merged
    }

    private fun collectionHeroRequestKey(
        collections: List<Collection>,
        addons: List<ManagedAddon>,
        snapshot: HomeCatalogSettingsSnapshot,
        requestKey: String?,
    ): String = buildString {
        append(requestKey.orEmpty())
        append("|hideUnreleased=")
        append(snapshot.hideUnreleasedContent)
        append("|collections=")
        collections.forEach { collection ->
            val preference = snapshot.preferences["collection_${collection.id}"]
            append(collection.id)
            append(":")
            append(preference?.order ?: Int.MAX_VALUE)
            append(":")
            collection.folders.forEach { folder ->
                append(folder.id)
                append("[")
                folder.resolvedSources.forEach { source ->
                    append(collectionSourceKey(source))
                    append(",")
                }
                append("]")
            }
            append(";")
        }
        append("|addons=")
        addons.forEach { addon ->
            append(addon.manifest?.id.orEmpty())
            append(":")
            append(addon.manifestUrl)
            append(":")
            append(addon.manifest?.catalogs?.size ?: 0)
            append(";")
        }
    }

    private fun collectionSourceKey(source: CollectionSource): String =
        source.catalogRouteKey()
}

private const val HOME_HERO_ITEM_LIMIT = 8
private const val HOME_COLLECTION_HERO_SOURCE_LIMIT = 6
private const val HOME_COLLECTION_HERO_SOURCE_ITEM_LIMIT = 8
private const val MAX_CATALOG_READS = 4
private const val INITIAL_ROWS = 4
private const val HOME_CATALOG_PREVIEW_FETCH_LIMIT = 18

internal fun isHomeCatalogStale(ageMs: Long, failed: Boolean): Boolean =
    ageMs >= (if (failed) 60_000L else 15 * 60_000L)

/** Only scheme, normalized host and port. The origin never leaves the in-memory lookup. */
internal data class CatalogWindow(val origin: String? = null, val waitMs: Long = 0)
internal expect fun catalogWindow(manifestUrl: String): CatalogWindow
