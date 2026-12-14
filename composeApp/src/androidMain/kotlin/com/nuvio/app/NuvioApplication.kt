package com.nuvio.app

import android.app.Application
import android.content.Context
import android.os.Build
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.network.cachecontrol.CacheControlCacheStrategy
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import com.nuvio.app.core.network.AppDns
import com.nuvio.app.core.network.NetworkErrorInterceptor
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.network.withAppDns
import com.nuvio.app.core.poster.CustomPosterFallbackInterceptor
import com.nuvio.app.features.player.LivePlaybackTrace
import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import com.nuvio.app.features.servers.plex.PlexArtworkInterceptor
import com.nuvio.app.features.servers.silo.SiloArtworkInterceptor
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp

/**
 * Custom Application class that implements [SingletonImageLoader.Factory] to guarantee
 * the Coil ImageLoader (with [CustomPosterFallbackInterceptor]) is created before any
 * image request. Without this, Coil's auto-init ContentProvider creates the singleton
 * before MainActivity.onCreate, and interceptors registered later are ignored.
 */
class NuvioApplication : Application(), SingletonImageLoader.Factory {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        com.nuvio.app.features.home.components.prefetchContinueWatching =
            base.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == false
        AppDns.initialize(base)
        LivePlaybackTrace.initialize(base)
        com.nuvio.app.features.player.PlaybackAttemptTrace.initialize(base)
        val playbackHttp = base.getSharedPreferences("playback_http", Context.MODE_PRIVATE)
        // attachBaseContext runs before the first player or stream lookup. A saved choice wins.
        val defaultMode = when (base.packageName) {
            "com.nuvio.plus.performance", "com.nuvio.plus.performance.teste",
            "com.nuvio.plus.performance.teste166", "com.nuvio.plus.performance.preview" -> PlaybackHttpMode.AlwaysAllow
            else -> PlaybackHttpMode.Ask
        }
        PlaybackHttpPolicy.initialize(playbackHttp.getString("mode", null), defaultMode) { mode ->
            playbackHttp.edit().putString("mode", mode).commit()
        }
        if (AppDns.activeCloudflare) {
            SupabaseProvider.httpEngineFactory = { OkHttp.create { config { withAppDns() } } }
        }
    }

    override fun newImageLoader(context: android.content.Context): ImageLoader {
        return ImageLoader.Builder(context)
            .crossfade(true)
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .components {
                add(CustomPosterFallbackInterceptor())
                add(PlexArtworkInterceptor())
                add(SiloArtworkInterceptor())
                add(SvgDecoder.Factory())
                add(
                    KtorNetworkFetcherFactory(
                        httpClient = {
                            HttpClient(OkHttp) {
                                engine {
                                    config { withAppDns() }
                                    addInterceptor(NetworkErrorInterceptor())
                                }
                            }
                        },
                        cacheStrategy = { CacheControlCacheStrategy() },
                    ),
                )
                if (Build.VERSION.SDK_INT >= 28) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .build()
    }
}
