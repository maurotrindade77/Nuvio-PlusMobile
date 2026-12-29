package com.nuvio.app.features.downloads

import android.content.Context
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.player.retryAfterDelayMs
import com.nuvio.app.features.player.PlaybackHttpMode
import com.nuvio.app.features.player.PlaybackHttpPolicy
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Interceptor
import okhttp3.Response

internal object PlaybackPriority {
    private val surfaces = AtomicInteger()
    val inUse get() = surfaces.get() > 0
    fun attach() { surfaces.incrementAndGet() }
    fun detach() { surfaces.decrementAndGet() }
}

internal class DownloadRevoked : IOException("Source disabled")
internal class DownloadDeferred(val receivedRedirect: Boolean = false) : IOException("Server requested a delay")

internal fun DownloadItem.allowsDownload(manifest: String? = null): Boolean {
    if (sourceUrl.startsWith("http://", true)) {
        when (PlaybackHttpPolicy.state.value.mode) {
            PlaybackHttpMode.Block -> return false
            PlaybackHttpMode.Ask -> if (!httpConsent) return false
            PlaybackHttpMode.AlwaysAllow -> Unit
        }
    }
    val profile = addonProfile ?: return true
    val provider = providerAddonId?.takeIf { it.startsWith("addon:") }
        ?.let { id -> id.indexOf(":http").takeIf { it >= 0 }?.let { id.substring(it + 1) } }
    if (provider == null && manifest == null) return true
    val installed = AddonStorage.loadInstalledAddonUrls(profile)
    val states = AddonStorage.loadAddonEnabledStates(profile)
    return listOfNotNull(provider, manifest).all { it in installed && states[it] != false }
}

// Check each redirect hop too. Deadlines survive process death and manual retries.
// Only the host and expiry are stored, never a path, query or authorization value.
internal class DownloadBackoff(context: Context, private val now: () -> Long = System::currentTimeMillis) : Interceptor {
    private val deadlines = context.getSharedPreferences("vod_wait", Context.MODE_PRIVATE)
    // Each transfer attempt has its own interceptor. The per-host store is shared.
    var waitUntilMs: Long = 0L
        private set

    override fun intercept(chain: Interceptor.Chain): Response {
        val host = chain.request().url.host
        val until = deadlines.getLong(host, 0L)
        if (until > now()) {
            waitUntilMs = until
            throw DownloadDeferred()
        }
        if (until > 0L) deadlines.edit().remove(host).apply()
        val response = chain.proceed(chain.request())
        if (response.code == 429 || response.code == 503 || response.isRedirect) {
            val start = now()
            val wait = retryAfterDelayMs(response.header("Retry-After"), start)
                ?: if (response.isRedirect) 0L else 30_000L
            if (wait > 0L) {
                val end = start + wait.coerceAtMost(Long.MAX_VALUE - start)
                waitUntilMs = end
                deadlines.edit().putLong(host, end).apply()
                if (response.isRedirect) {
                    response.close()
                    throw DownloadDeferred(receivedRedirect = true)
                }
            }
        }
        return response
    }
}
