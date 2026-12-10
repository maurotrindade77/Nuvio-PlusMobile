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
    ): Map<Pair<Int, Int>, Double> =
        alignEpisodeRatings(addonEpisodes, getExternalEpisodes(imdbId, tmdbId))

    private suspend fun getExternalEpisodes(
        imdbId: String?,
        tmdbId: Int?,
    ): List<ExternalEpisodeRating> {
        val normalizedImdbId = normalizeImdbId(imdbId)
        val normalizedTmdbId = tmdbId?.takeIf { it > 0 }
        if (normalizedImdbId == null && normalizedTmdbId == null) return emptyList()

        val cacheKey = "imdb:$normalizedImdbId|tmdb:$normalizedTmdbId"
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
                    ).also { episodes ->
                        mutex.withLock {
                            if (requestedGeneration == generation.value) {
                                cache[cacheKey] = CacheEntry(
                                    episodes = episodes,
                                    expiresAtMs = currentTimeMs() + if (episodes.isEmpty()) EMPTY_TTL_MS else CACHE_TTL_MS,
                                )
                                if (cache.size > MAX_CACHE) cache.remove(cache.keys.first())
                            }
                        }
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

    private suspend fun fetchEpisodeRatings(
        imdbId: String?,
        tmdbId: Int?,
    ): List<ExternalEpisodeRating> {
        if (!imdbId.isNullOrBlank()) {
            val primary = toEpisodeRatings(ImdbTapframeApi.getSeasonRatings(imdbId))
            if (primary.any { it.rating != null }) return primary
            log.w { "Primary episode ratings empty for imdbId=$imdbId, trying fallback" }
        }

        if (tmdbId != null) {
            return toEpisodeRatings(SeriesGraphApi.getSeasonRatings(tmdbId))
        }

        return emptyList()
    }

    private fun toEpisodeRatings(payload: List<SeriesGraphSeasonRatingsDto>): List<ExternalEpisodeRating> =
        payload.flatMap { season ->
            season.episodes.orEmpty().mapNotNull { episode ->
                ExternalEpisodeRating(
                    season = episode.seasonNumber ?: return@mapNotNull null,
                    episode = episode.episodeNumber ?: return@mapNotNull null,
                    airDate = episode.airDate,
                    rating = episode.voteAverage?.takeIf { it > 0.0 },
                )
            }
        }

    private fun normalizeImdbId(value: String?): String? =
        value
            ?.trim()
            ?.substringBefore(':')
            ?.takeIf { it.startsWith("tt", ignoreCase = true) }

    private fun currentTimeMs(): Long = LibraryClock.nowEpochMs()

    private const val MAX_CACHE = 64
    private const val EMPTY_TTL_MS = 2L * 60 * 1000
    private const val CACHE_TTL_MS = 30L * 60L * 1000L
}
