package com.nuvio.app.features.details

import co.touchlab.kermit.Logger
import com.nuvio.app.features.library.LibraryClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object ImdbEpisodeRatingsRepository {
    private data class CacheEntry(
        val episodes: List<ExternalEpisodeRating>,
        val expiresAtMs: Long,
    )

    private val log = Logger.withTag("ImdbEpisodeRatingsRepo")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val cache = LinkedHashMap<String, CacheEntry>()
    private val generation = MutableStateFlow(0L)
    private var cacheGeneration = 0L
    private val inFlight = mutableMapOf<String, Deferred<List<ExternalEpisodeRating>>>()

    internal suspend fun getEpisodeRatings(
        imdbId: String?,
        tmdbId: Int?,
        addonEpisodes: List<AddonEpisodeAirDate>,
        owner: String = "",
        resolveTmdb: suspend () -> Int? = { null },
        publish: (Map<Pair<Int, Int>, ExternalEpisodeRating>) -> Unit = {},
    ): Map<Pair<Int, Int>, ExternalEpisodeRating> {
        val primaryId = normalizeImdbId(imdbId)
        val primary = if (primaryId != null) {
            alignRequestedRatings(addonEpisodes, getExternalEpisodes(owner, primaryId, null))
        } else emptyMap()
        if (primary.isNotEmpty()) publish(primary)
        if (primary.isNotEmpty() && addonEpisodes.all { it.season != null && it.episode != null && primary.containsKey(it.season to it.episode) }) return primary
        val secondaryId = tmdbId?.takeIf { it > 0 } ?: resolveTmdb() ?: return primary
        val secondary = alignRequestedRatings(addonEpisodes, getExternalEpisodes(owner, null, secondaryId))
        val merged = secondary + primary
        log.i { "IMDb matches: primary=${primary.size}, additional=${merged.size - primary.size}" }
        return merged
    }

    private suspend fun getExternalEpisodes(
        owner: String,
        imdbId: String?,
        tmdbId: Int?,
    ): List<ExternalEpisodeRating> {
        val normalizedImdbId = normalizeImdbId(imdbId)
        val normalizedTmdbId = tmdbId?.takeIf { it > 0 }
        if (normalizedImdbId == null && normalizedTmdbId == null) return emptyList()

        val cacheKey = "$owner|imdb:$normalizedImdbId|tmdb:$normalizedTmdbId"
        val deferred = mutex.withLock {
            val requestedGeneration = generation.value
            if (requestedGeneration != cacheGeneration) {
                cacheGeneration = requestedGeneration
                cache.clear()
                inFlight.values.forEach { it.cancel() }
                inFlight.clear()
            }
            val now = currentTimeMs()
            cache[cacheKey]?.let { cached ->
                if (cached.expiresAtMs > now) return cached.episodes
                cache.remove(cacheKey)
            }

            inFlight[cacheKey] ?: scope.async {
                try {
                    fetchEpisodeRatings(
                        imdbId = normalizedImdbId,
                        tmdbId = normalizedTmdbId,
                    ).let { page ->
                        mutex.withLock {
                            if (requestedGeneration == generation.value) {
                                cache[cacheKey] = CacheEntry(
                                    episodes = page.episodes,
                                    expiresAtMs = currentTimeMs() + page.ttl,
                                )
                                if (cache.size > MAX_CACHE) cache.remove(cache.keys.first())
                            }
                        }
                        page.episodes
                    }
                } finally {
                    mutex.withLock {
                        if (requestedGeneration == cacheGeneration) inFlight.remove(cacheKey)
                    }
                }
            }.also { created ->
                inFlight[cacheKey] = created
            }
        }

        return deferred.await()
    }

    fun clearCache() {
        generation.update { it + 1 }
    }

    private data class RatingsPage(val episodes: List<ExternalEpisodeRating>, val ttl: Long)

    private suspend fun fetchEpisodeRatings(
        imdbId: String?,
        tmdbId: Int?,
    ): RatingsPage {
        val provider = if (imdbId != null) "Tapframe" else "SeriesGraph"
        val payload = if (imdbId != null) ImdbTapframeApi.getSeasonRatings(imdbId)
            else SeriesGraphApi.getSeasonRatings(requireNotNull(tmdbId))
        val result = payload as? SeasonResult
        val episodes = toEpisodeRatings(payload, provider, imdbId ?: tmdbId.toString())
        val ttl = if (episodes.isEmpty() || result != null && result.category != "valid") EMPTY_TTL_MS else CACHE_TTL_MS
        log.i { "provider=$provider state=${result?.category ?: "response"} count=${episodes.size}" }
        return RatingsPage(episodes, maxOf(ttl, (result?.retryAt ?: 0L) - currentTimeMs()))
    }

    private fun toEpisodeRatings(payload: List<SeriesGraphSeasonRatingsDto>, provider: String, seriesId: String): List<ExternalEpisodeRating> =
        payload.flatMap { season ->
            season.episodes.orEmpty().mapNotNull { episode ->
                ExternalEpisodeRating(
                    season = episode.seasonNumber ?: return@mapNotNull null,
                    episode = episode.episodeNumber ?: return@mapNotNull null,
                    airDate = episode.airDate,
                    rating = episode.voteAverage?.takeIf { it > 0.0 && it <= 10.0 },
                    episodeId = episode.tconst?.takeUnless { it == seriesId },
                    provider = provider,
                    seriesId = seriesId,
                )
            }
        }

    private fun normalizeImdbId(value: String?): String? =
        value
            ?.trim()
            ?.substringBefore(':')
            ?.takeIf { it.matches(Regex("tt[0-9]+")) }

    private fun currentTimeMs(): Long = LibraryClock.nowEpochMs()

    private const val MAX_CACHE = 64
    private const val EMPTY_TTL_MS = 20_000L
    private const val CACHE_TTL_MS = 5L * 60L * 1000L
}
