package com.nuvio.app.features.player

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.episodeCode
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId

// Project only display metadata. A downloaded item never supplies stream links,
// request headers or a stored local URI to the catalogue or source picker.
internal fun List<DownloadItem>.savedEpisodesFor(parentId: String): List<MetaVideo> =
    asSequence()
        .filter { it.isPlayable && it.isEpisode && it.parentMetaId == parentId && parentId.isNotBlank() }
        .distinctBy { it.logicalContentKey }
        .sortedWith(compareBy({ it.seasonNumber }, { it.episodeNumber }))
        .map { item ->
            MetaVideo(
                id = item.videoId.takeIf { it.isNotBlank() }
                    ?: buildPlaybackVideoId(parentId, item.seasonNumber, item.episodeNumber),
                title = item.episodeTitle?.takeIf { it.isNotBlank() } ?: item.episodeCode().orEmpty(),
                season = item.seasonNumber,
                episode = item.episodeNumber,
                thumbnail = item.episodeThumbnail,
            )
        }
        .toList()

// Sparse downloads alone never establish a season boundary. Only a cached,
// contiguous catalogue can confirm the finale and the following premiere.
// Return the saved row so a catalogue stream cannot be selected by this path.
internal fun List<MetaVideo>.nextSavedEpisode(
    season: Int,
    episode: Int,
    catalogue: List<MetaVideo> = emptyList(),
): MetaVideo? {
    val current = singleOrNull { it.season == season && it.episode == episode } ?: return null
    if (episode == Int.MAX_VALUE) return null
    firstOrNull { it.season == season && it.episode == episode + 1 }?.let { return it }
    if (season !in 1 until Int.MAX_VALUE || episode < 1 || catalogue.isEmpty()) return null
    if (any { it.season == season && (it.episode ?: 0) > episode }) return null

    val premiere = singleOrNull { it.season == season + 1 && it.episode == 1 } ?: return null
    val prior = catalogue.filter { it.season == season }
    if (prior.size != episode || prior.any { (it.episode ?: 0) !in 1..episode } ||
        prior.distinctBy { it.episode }.size != episode ||
        prior.none { it.episode == episode && it.id == current.id }
    ) return null
    val first = catalogue.singleOrNull { it.season == season + 1 && (it.episode ?: 0) <= 1 } ?: return null
    return premiere.takeIf { first.episode == 1 && first.id == premiere.id && first.available }
}

// A saved file has no release date of its own. Preserve a known air date for
// the exact edition, without copying streams, URLs or replacing its video id.
internal fun MetaVideo.releaseFromCatalogue(catalogue: List<MetaVideo>): String? =
    released ?: catalogue.singleOrNull {
        it.season == season && it.episode == episode && it.id == id
    }?.released

internal fun NextEpisodeInfo.findIn(videos: List<MetaVideo>): MetaVideo? =
    videos.firstOrNull { it.id == videoId && it.season == season && it.episode == episode }
