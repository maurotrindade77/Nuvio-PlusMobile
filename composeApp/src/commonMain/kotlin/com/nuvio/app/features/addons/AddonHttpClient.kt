package com.nuvio.app.features.addons

import com.nuvio.app.features.player.PlaybackHttpConfiguration

internal suspend fun fetchAddonResponseText(
    url: String,
    forceRefresh: Boolean = false,
): String =
    if (forceRefresh) {
        httpGetTextWithHeaders(
            url = url,
            headers = mapOf("Cache-Control" to "no-cache"),
        )
    } else {
        httpGetText(url)
    }

/** The installed add-on's stream resource is the only add-on request using playback HTTP rules. */
internal expect suspend fun fetchPlaybackAddonStreamsResponse(
    url: String,
    forceRefresh: Boolean,
    configuration: PlaybackHttpConfiguration,
): String
