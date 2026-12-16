package com.nuvio.app.features.details

import com.nuvio.app.core.time.isoEpochDay
import com.nuvio.app.core.time.parseIsoCalendarDate
import com.nuvio.app.features.library.LibraryClock

internal data class AddonEpisodeAirDate(
    val season: Int?,
    val episode: Int?,
    val released: String?,
    val episodeId: String? = null,
    val imdbSeason: Int? = null,
    val imdbEpisode: Int? = null,
)

internal data class ExternalEpisodeRating(
    val season: Int,
    val episode: Int,
    val airDate: String?,
    val rating: Double?,
    val episodeId: String? = null,
    val provider: String? = null,
    val seriesId: String? = null,
)

private data class DatedEpisode(
    val season: Int,
    val episode: Int,
    val day: Long?,
    val rating: Double? = null,
)

private const val MILLIS_PER_DAY = 86_400_000L

internal fun alignEpisodeRatings(
    addonEpisodes: List<AddonEpisodeAirDate>,
    externalEpisodes: List<ExternalEpisodeRating>,
    today: Long = LibraryClock.nowEpochMs() / MILLIS_PER_DAY,
): Map<Pair<Int, Int>, Double> {
    val byNumber = externalEpisodes
        .mapNotNull { episode -> episode.rating?.let { (episode.season to episode.episode) to it } }
        .toMap()

    val addonRegular = addonEpisodes
        .mapNotNull { addon ->
            val season = addon.season?.takeIf { it > 0 } ?: return@mapNotNull null
            val episode = addon.episode ?: return@mapNotNull null
            DatedEpisode(season, episode, parseAirDay(addon.released))
        }
        .distinctBy { it.season to it.episode }
        .sortedWith(compareBy(DatedEpisode::season, DatedEpisode::episode))
    val externalRegular = externalEpisodes
        .filter { it.season > 0 }
        .distinctBy { it.season to it.episode }
        .sortedWith(compareBy(ExternalEpisodeRating::season, ExternalEpisodeRating::episode))
        .map { DatedEpisode(it.season, it.episode, parseAirDay(it.airDate), it.rating) }

    if (addonRegular.isEmpty() || externalRegular.isEmpty()) return byNumber
    if (addonRegular.map { it.season }.toSet() == externalRegular.map { it.season }.toSet()) return byNumber

    val addonAired = addonRegular.filter { it.day == null || it.day <= today }
    val externalAired = externalRegular.filter { it.day == null || it.day <= today }
    if (addonAired.size == externalAired.size) {
        return buildAlignedRatings(byNumber, addonAired.zip(externalAired))
    }

    val addonByDay = addonRegular.filter { it.day != null }.groupBy { it.day!! }
    val externalByDay = externalRegular.filter { it.day != null }.groupBy { it.day!! }
    if (addonByDay.isEmpty() || externalByDay.isEmpty()) return byNumber

    val matches = addonByDay.flatMap { (day, sameDayAddon) ->
        val sameDayExternal = (externalByDay[day] ?: externalByDay[day - 1] ?: externalByDay[day + 1])
            ?.takeIf { it.size == sameDayAddon.size }
            ?: return@flatMap emptyList()
        sameDayAddon.zip(sameDayExternal)
    }
    return buildAlignedRatings(byNumber, matches)
}

private fun buildAlignedRatings(
    byNumber: Map<Pair<Int, Int>, Double>,
    matches: List<Pair<DatedEpisode, DatedEpisode>>,
): Map<Pair<Int, Int>, Double> = buildMap {
    byNumber.forEach { (key, rating) -> if (key.first == 0) put(key, rating) }
    matches.forEach { (addon, external) ->
        external.rating?.let { put(addon.season to addon.episode, it) }
    }
}

private fun parseAirDay(value: String?): Long? =
    parseIsoCalendarDate(value?.trim()?.take(10))?.let(::isoEpochDay)

/** Match only requested cards. Never infer an episode from its position in a response. */
internal fun alignRequestedRatings(
    requested: List<AddonEpisodeAirDate>,
    rows: List<ExternalEpisodeRating>,
): Map<Pair<Int, Int>, ExternalEpisodeRating> {
    if (requested.isEmpty()) return rows.groupBy { it.season to it.episode }
        .mapNotNull { (key, group) -> group.singleOrNull()?.takeIf { it.rating != null }?.let { key to it } }
        .toMap()
    // Badges are addressed by local season/episode. Two different videos at that
    // address cannot be disambiguated by the view, even if each has its own IMDb ID.
    val cards = requested.distinct().filter { it.season != null && it.episode != null }
    val unique = cards.groupBy { it.season to it.episode }.values.mapNotNull { it.singleOrNull() }
    fun AddonEpisodeAirDate.number() = (imdbSeason ?: season!!) to (imdbEpisode ?: episode!!)
    val byId = rows.filter { it.episodeId != null }.groupBy { it.episodeId }
    val byNumber = rows.groupBy { it.season to it.episode }
    val byDay = rows.filter { it.season > 0 }.groupBy { parseAirDay(it.airDate) }
    val days = cards.groupingBy { parseAirDay(it.released) }.eachCount()
    val ids = cards.groupingBy { it.episodeId }.eachCount()
    val numbers = cards.groupingBy { it.number() }.eachCount()
    val used = mutableSetOf<ExternalEpisodeRating>()
    val result = mutableMapOf<Pair<Int,Int>, ExternalEpisodeRating>()
    // Each row can be claimed once. Ambiguous stronger matches never fall back to a date.
    for (priority in 0..2) for (card in unique) {
        val key = card.season!! to card.episode!!
        val number = card.number()
        val id = card.episodeId
        val day = parseAirDay(card.released)
        val candidate = when {
            id != null && id in byId -> if (priority == 0 && ids[id] == 1) byId[id]?.singleOrNull() else null
            number in byNumber -> if (priority == 1 && numbers[number] == 1) byNumber[number]?.singleOrNull() else null
            priority == 2 && number.first > 0 && day != null && days[day] == 1 ->
                byDay[day]?.singleOrNull()?.takeIf { (it.season to it.episode) !in numbers }
            else -> null
        } ?: continue
        if (id != null && candidate.episodeId != null && id != candidate.episodeId) continue
        if (candidate.episodeId != null && (byId[candidate.episodeId]?.size != 1 ||
                id == null && candidate.episodeId in ids)) continue
        if ((number.first == 0) != (candidate.season == 0)) continue
        if (candidate.rating != null && used.add(candidate)) result[key] = candidate
    }
    return result
}
