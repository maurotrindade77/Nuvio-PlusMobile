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

// A sparse download list gives no evidence about missing episodes or season
// boundaries. Leave jumps to the episode picker unless shuffle was requested.
internal fun List<MetaVideo>.nextSavedEpisode(season: Int, episode: Int): MetaVideo? {
    if (episode == Int.MAX_VALUE || none { it.season == season && it.episode == episode }) return null
    return firstOrNull { it.season == season && it.episode == episode + 1 }
}

internal fun NextEpisodeInfo.findIn(videos: List<MetaVideo>): MetaVideo? =
    videos.firstOrNull { it.id == videoId && it.season == season && it.episode == episode }
