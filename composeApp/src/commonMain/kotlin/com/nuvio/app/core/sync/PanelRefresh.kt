package com.nuvio.app.core.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** One instance per signed-in profile. Recomposition and the first visit are not returns. */
internal class NavigationReturn {
    private var previousPlayer = false
    private var previousHome: Boolean? = null

    fun update(player: Boolean, home: Boolean): Boolean {
        val returned = (previousPlayer && !player) || (previousHome == false && home)
        previousPlayer = player
        previousHome = home
        return returned
    }
}

/** Called under the account sync lock. Only a new foreground event can start another pull. */
internal class PanelFreshness(private val clock: TimeSource = TimeSource.Monotonic) {
    private var profile: Int? = null
    private var mark: TimeMark? = null

    fun due(profileId: Int): Boolean =
        profile != profileId || (mark?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE) >= 15 * 60_000L

    fun record(profileId: Int) {
        profile = profileId
        mark = clock.markNow()
    }
}

/** Keep settings, addon definitions and Home preferences ordered. No automatic retries. */
internal suspend fun refreshPanel(
    current: () -> Boolean,
    settings: suspend () -> Unit,
    addons: suspend () -> Unit,
    catalogs: suspend () -> Unit,
): Int {
    var failures = 0
    for (pull in listOf(settings, addons, catalogs)) {
        currentCoroutineContext().ensureActive()
        if (!current()) throw CancellationException("Profile changed")
        try {
            pull()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failures++
        }
    }
    return failures
}
