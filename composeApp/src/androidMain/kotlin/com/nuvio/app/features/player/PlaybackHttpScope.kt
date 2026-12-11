package com.nuvio.app.features.player

import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Dispatcher

/** One dispatcher for the complete lifetime of a selected source, including late requests. */
internal class PlaybackHttpScope(
    private val config: PlaybackHttpConfiguration,
    private val temporaryConsentAllowed: Boolean = true,
    private val currentConfiguration: () -> PlaybackHttpConfiguration = { PlaybackHttpPolicy.state.value },
) : AutoCloseable {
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
    }
}
