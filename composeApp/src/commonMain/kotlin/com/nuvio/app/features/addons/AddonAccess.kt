package com.nuvio.app.features.addons

import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Each uninterrupted installation gets one token, retired even on a rapid disable/enable. */
internal class AddonAccess private constructor(
    private val url: String,
    val permit: Any,
    private val profile: Int,
    private val account: AddonAccount?,
) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    fun allowed(): Boolean =
        ProfileRepository.activeProfileId == profile &&
            currentAddonAccount() == account &&
            synchronized(lock) { permits[url] === permit } &&
            AddonRepository.uiState.value.addons.any { it.enabled && it.manifestUrl == url }

    companion object Key : kotlin.coroutines.CoroutineContext.Key<AddonAccess> {
        private val lock = SynchronizedObject()
        private val permits = mutableMapOf<String, Any>()
        private val resources = setOf("catalog", "meta", "stream", "subtitles", "player", "library")

        fun revoke(url: String) {
            synchronized(lock) { permits.remove(url) }
        }

        fun reset() {
            synchronized(lock) { permits.clear() }
        }

        fun capture(addon: ManagedAddon) =
            AddonAccess(
                addon.manifestUrl,
                synchronized(lock) { permits.getOrPut(addon.manifestUrl) { Any() } },
                ProfileRepository.activeProfileId,
                currentAddonAccount(),
            )

        fun forRequest(url: String): AddonAccess? {
            val path = url.substringBefore('?')
            val query = url.substringAfter('?', "")
            val addon =
                AddonRepository.uiState.value.addons.firstOrNull {
                    val manifest = it.manifestUrl
                    if (url == manifest) return@firstOrNull true
                    if (query != manifest.substringAfter('?', "")) return@firstOrNull false
                    val base = addonTransportBaseUrl(manifest) + "/"
                    path.startsWith(base) &&
                        path.substring(base.length).substringBefore('/') in resources
                } ?: return null
            return capture(addon)
        }
    }
}

internal class AddonHttpFailure(
    override val status: Int,
    message: String,
    override val waitMs: Long = 0L,
) : Exception(message), AddonPause

internal interface AddonPause {
    val status: Int
    val waitMs: Long
}
