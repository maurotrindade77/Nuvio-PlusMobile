package com.nuvio.app.features.player

import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Dispatcher

/** One dispatcher for the complete lifetime of a selected source, including late requests. */
internal class PlaybackHttpScope(
    private val config: PlaybackHttpConfiguration,
    private val temporaryConsentAllowed: Boolean = true,
    private val currentConfiguration: () -> PlaybackHttpConfiguration = { PlaybackHttpPolicy.state.value },
) : AutoCloseable {
    var usage: com.nuvio.app.PlaybackUsage? = null
    private val closed = AtomicBoolean(false)
    private val approved = AtomicBoolean(false)
    private val declined = AtomicBoolean(false)
    val dispatcher = Dispatcher()
    val isCurrent: Boolean get() = !closed.get() && currentConfiguration() == config
    val canAsk: Boolean get() = isCurrent && temporaryConsentAllowed && !declined.get() &&
        !approved.get() && config.mode == PlaybackHttpMode.Ask

    fun grantOnce(): Boolean {
        if (!canAsk) return false
        approved.set(true)
        return true
    }

    fun decline() {
        declined.set(true)
    }

    fun ensureCurrent() {
        if (!isCurrent) throw MediaTransportException(MediaTransportFailure.Revoked)
    }

    fun authorizeDowngrade(reason: MediaTransportFailure) {
        ensureCurrent()
        if (config.mode == PlaybackHttpMode.AlwaysAllow || approved.get()) return
        throw MediaTransportException(reason, requiresConsent = canAsk)
    }

    override fun close() {
        closed.set(true)
        dispatcher.cancelAll()
        usage?.flush()
    }
}

/** This exception is intentionally limited to the personal Full packages. */
internal fun initialHttpMode(packageName: String) = when (packageName) {
    "com.nuvio.plus.performance", "com.nuvio.plus.performance.teste",
    "com.nuvio.plus.performance.teste166", "com.nuvio.plus.performance.preview",
    "com.nuvio.plus.performance.beta10", "com.nuvio.plus.performance.beta11",
    "com.nuvio.plus.performance.beta12", "com.nuvio.plus.performance.beta13",
    "com.nuvio.plus.performance.beta14", "com.nuvio.plus.performance.beta15",
    "com.nuvio.plus.performance.beta16", "com.nuvio.plus.performance.beta17",
    "com.nuvio.plus.performance.beta18", "com.nuvio.plus.performance.beta19",
    "com.nuvio.plus.performance.beta20",
    "com.nuvio.plus.performance.beta21",
    "com.nuvio.plus.performance.beta22",
    "com.nuvio.plus.performance.beta23",
    "com.nuvio.plus.performance.beta24",
    "com.nuvio.plus.performance.beta25",
    "com.nuvio.plus.performance.beta26",
    "com.nuvio.plus.performance.beta27",
    "com.nuvio.plus.performance.beta28", "com.nuvio.plus.performance.beta28r2",
    "com.nuvio.plus.performance.beta29", "com.nuvio.plus.performance.beta29r2",
    "com.nuvio.plus.performance.beta30", "com.nuvio.plus.performance.beta31",
    "com.nuvio.plus.performance.beta32",
    "com.nuvio.plus.performance.beta33" -> PlaybackHttpMode.AlwaysAllow
    else -> PlaybackHttpMode.Ask
}
