package com.nuvio.app.features.player

import android.content.Context
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource

internal object PlatformPlaybackDataSourceFactory {
    fun create(
        context: Context,
        defaultRequestHeaders: Map<String, String>,
        defaultResponseHeaders: Map<String, String>,
        useYoutubeChunkedPlayback: Boolean,
        useLongReadTimeout: Boolean = false,
        sourceUrl: String? = null,
        eventListenerFactory: okhttp3.EventListener.Factory = okhttp3.EventListener.Factory { okhttp3.EventListener.NONE },
        externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle> = emptyList(),
        httpScope: PlaybackHttpScope? = null,
        adaptive: Boolean = false,
        progressive: ProgressiveRangeCheck? = null,
    ): DataSource.Factory {
        val httpFactory = PlayerPlaybackNetworking.createHttpDataSourceFactory(
            defaultRequestHeaders,
            useLongReadTimeout,
            sourceUrl,
            eventListenerFactory,
            httpScope,
            adaptive = adaptive,
            progressive = progressive,
        )
        val subtitleHeaderFactory = SubtitleRequestHeaderDataSourceFactory(
            upstreamFactory = httpFactory,
            externalSubtitles = externalSubtitles
        )
        val baseFactory: DataSource.Factory = DefaultDataSource.Factory(context, subtitleHeaderFactory)
        return if (defaultResponseHeaders.isEmpty()) {
            baseFactory
        } else {
            ResponseHeaderOverridingDataSourceFactory(
                upstreamFactory = baseFactory,
                defaultResponseHeaders = defaultResponseHeaders,
            )
        }
    }
}
