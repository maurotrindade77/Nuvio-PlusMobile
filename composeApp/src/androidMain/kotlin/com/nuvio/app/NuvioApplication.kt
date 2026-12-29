package com.nuvio.app

import android.app.Application
import android.content.Context
import android.os.Build
import coil3.ImageLoader
import coil3.memory.MemoryCache
import kotlinx.coroutines.Dispatchers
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
        MobileUsage.initialize(base)
        LivePlaybackTrace.initialize(base)
        com.nuvio.app.features.player.PlaybackAttemptTrace.initialize(base)
        val playbackHttp = base.getSharedPreferences("playback_http", Context.MODE_PRIVATE)
        // attachBaseContext runs before the first player or stream lookup. A saved choice wins.
        val defaultMode = com.nuvio.app.features.player.initialHttpMode(base.packageName)
        PlaybackHttpPolicy.initialize(playbackHttp.getString("mode", null), defaultMode) { mode ->
            playbackHttp.edit().putString("mode", mode).commit()
        }
        if (AppDns.activeCloudflare) {
            SupabaseProvider.httpEngineFactory = { OkHttp.create { config { withAppDns() } } }
        }
    }

    override fun newImageLoader(context: android.content.Context): ImageLoader {
        val lowRam = context.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true
        return ImageLoader.Builder(context)
            // Avoid parallel bitmap spikes on large shelves and leave room for the decoder.
            .decoderCoroutineContext(Dispatchers.IO.limitedParallelism(if (lowRam) 1 else 3))
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, if (lowRam) 0.12 else 0.20).build() }
            .crossfade(if (lowRam) 0 else 120)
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
