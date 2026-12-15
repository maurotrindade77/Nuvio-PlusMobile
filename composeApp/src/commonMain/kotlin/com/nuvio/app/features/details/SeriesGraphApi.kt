package com.nuvio.app.features.details

import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

internal object SeriesGraphApi {
    suspend fun getSeasonRatings(tmdbId: Int): List<SeriesGraphSeasonRatingsDto> =
        requestSeasonRatings(
            baseUrl = ImdbEpisodeRatingsConfig.IMDB_RATINGS_API_BASE_URL,
            showId = tmdbId.toString(),
        )
}

internal object ImdbTapframeApi {
    suspend fun getSeasonRatings(imdbId: String): List<SeriesGraphSeasonRatingsDto> =
        requestSeasonRatings(
            baseUrl = ImdbEpisodeRatingsConfig.IMDB_TAPFRAME_API_BASE_URL,
            showId = imdbId,
        )
}

@Serializable
internal data class SeriesGraphEpisodeRatingDto(
    @SerialName("season_number") val seasonNumber: Int? = null,
    @SerialName("episode_number") val episodeNumber: Int? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    val name: String? = null,
    val tconst: String? = null,
    @SerialName("air_date") val airDate: String? = null,
)

@Serializable
internal data class SeriesGraphSeasonRatingsDto(
    val episodes: List<SeriesGraphEpisodeRatingDto>? = null,
)

private val seriesGraphLog = Logger.withTag("SeriesGraphApi")
private val seriesGraphJson = Json { ignoreUnknownKeys = true }

private suspend fun requestSeasonRatings(
    baseUrl: String,
    showId: String,
): List<SeriesGraphSeasonRatingsDto> {
    val resolvedBaseUrl = baseUrl.trim().trimEnd('/')
    if (resolvedBaseUrl.isBlank()) {
        seriesGraphLog.w { "Ratings configuration absent" }
        return emptyList()
    }

    return runCatching {
        val response = withTimeoutOrNull(4500L) { httpRequestRaw(
            method = "GET",
            url = "$resolvedBaseUrl/api/shows/$showId/season-ratings",
            headers = mapOf("Accept" to "application/json"),
            body = "",
            followRedirects = false,
            maxResponseBodyBytes = 8 * 1024 * 1024,
        ) } ?: run {
            seriesGraphLog.w { "Ratings request timed out" }
            return emptyList()
        }
        if (response.status !in 200..299 || response.body.isBlank()) {
            seriesGraphLog.w { "Season ratings request failed (${response.status})" }
            return emptyList()
        }
        parseImdbSeasons(response.body).also { seasons ->
            seriesGraphLog.i { "IMDb episodes received: ${seasons.sumOf { it.episodes.orEmpty().size }}" }
        }
    }.onFailure { error ->
        if (error is CancellationException) throw error
        seriesGraphLog.w { if (error is IllegalArgumentException) "Incompatible ratings payload" else "Ratings network failure" }
    }.getOrDefault(emptyList())
}

// The current API also returns community_avg and vote_average. Neither proves IMDb provenance.
internal fun parseImdbSeasons(payload: String): List<SeriesGraphSeasonRatingsDto> =
    seriesGraphJson.parseToJsonElement(payload).jsonArray.map { season ->
        SeriesGraphSeasonRatingsDto(requireNotNull(season.jsonObject["episodes"]).jsonArray.mapNotNull { item ->
            val row = item.jsonObject
            fun field(name: String) = (row[name] as? JsonPrimitive)?.contentOrNull
            val votes = field("imdb_votes")
            if (votes != null && (votes.toLongOrNull() ?: 0) <= 0) return@mapNotNull null
            val score = field("imdb_rating")?.toDoubleOrNull()?.takeIf { it > 0 && it <= 10 }
                ?: return@mapNotNull null
            SeriesGraphEpisodeRatingDto(
                seasonNumber = field("season_number")?.toIntOrNull(),
                episodeNumber = field("episode_number")?.toIntOrNull(),
                voteAverage = score,
                tconst = field("tconst")?.takeIf { it.matches(Regex("tt[0-9]+")) },
                airDate = field("air_date"),
            )
        })
    }
