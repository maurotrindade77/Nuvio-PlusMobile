package com.nuvio.app

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlinx.serialization.Serializable

internal fun civilDay(time: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(time)

internal fun periodStart(today: String, period: Int): String {
    val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val date = Calendar.getInstance().apply { time = requireNotNull(format.parse(today)) }
    when (period) {
        0 -> date.add(Calendar.DATE, -((date.get(Calendar.DAY_OF_WEEK) + 5) % 7))
        1 -> {
            date.add(Calendar.YEAR, -1)
            date.add(Calendar.DATE, 1)
        }
        else -> date.set(Calendar.DAY_OF_YEAR, 1)
    }
    return format.format(date.time)
}

@Serializable
internal data class TvChannel(
    val origin: String, val id: String, val title: String, val provider: String, val time: Long = 0,
    val videoId: String? = null,
) {
    val key get() = "$origin:tv:$id"
}

@Serializable
internal data class Volume(
    val rx: Long? = null, val tx: Long? = null, val gap: Boolean = false,
    val wifi: Long = 0, val mobile: Long = 0, val unknown: Long = 0,
) {
    val total get() = (rx ?: 0L) + (tx ?: 0L)
    val known get() = rx != null || tx != null
    operator fun plus(other: Volume): Volume {
        fun sum(a: Long?, b: Long?) = if (a == null) b else a + (b ?: 0)
        return Volume(sum(rx, other.rx), sum(tx, other.tx),
            gap || other.gap || known && other.known && ((tx == null) != (other.tx == null) ||
                (rx == null) != (other.rx == null)),
            wifi + other.wifi, mobile + other.mobile, unknown + other.unknown)
    }
    fun onNetwork(network: Int) = when (network) {
        1 -> copy(wifi = total)
        2 -> copy(mobile = total)
        else -> copy(unknown = total)
    }
}

@Serializable
internal data class Reading(
    val boot: Int, val uid: Int, val time: Long, val uptime: Long,
    val day: String, val rx: Long, val tx: Long, val network: Int, val zone: String,
) {
    fun delta(previous: Reading?): Volume {
        if (previous == null || boot < 0 || previous.boot != boot || uid != previous.uid ||
            time < previous.time || uptime < previous.uptime) return Volume(gap = true)
        fun diff(now: Long, before: Long) = if (before < 0 || now < before) null else now - before
        val down = diff(rx, previous.rx)
        val up = diff(tx, previous.tx)
        return Volume(down, up, down == null || up == null || day != previous.day || zone != previous.zone)
            .onNetwork(if (network == previous.network) network else 0)
    }
}

@Serializable
internal data class Visit(
    val session: String, val key: String, val title: String, val source: String, val kind: String,
    val started: Long, val volume: Volume = Volume(), val watched: Long = 0,
)

@Serializable
internal data class ProfileUsage(
    val stars: List<TvChannel> = emptyList(),
    val recent: List<TvChannel> = emptyList(),
    val history: List<Visit> = emptyList(),
    val days: Map<String, Map<String, Volume>> = emptyMap(),
    val pending: Map<String, Volume> = emptyMap(),
    val since: String? = null,
    val interrupted: Boolean = false,
) {
    fun star(channel: TvChannel, selected: Boolean): ProfileUsage {
        if (stars.any { it.key == channel.key } == selected) return this
        return copy(stars = if (selected) listOf(channel) + stars else stars.filterNot { it.key == channel.key })
    }

    fun confirm(item: Visit, channel: TvChannel?, showHistory: Boolean = true): ProfileUsage {
        val newer = history.any { it.key == item.key && it.started > item.started }
        val newerChannel = channel == null || recent.any { it.key == channel.key && it.time > channel.time }
        return copy(
            history = if (!showHistory || newer) history else
                (listOf(item) + history.filterNot { it.key == item.key }).sortedByDescending { it.started }.take(10),
            recent = if (channel == null || newerChannel) recent else
                (listOf(channel) + recent.filterNot { it.key == channel.key }).sortedByDescending { it.time }.take(10),
            since = since ?: civilDay(item.started),
        )
    }

    fun add(item: Visit, day: String, bytes: Volume, duration: Long): ProfileUsage {
        val kinds = days[day].orEmpty()
        val updated = kinds + (item.kind to ((kinds[item.kind] ?: Volume()) + bytes))
        return copy(
            days = days + (day to updated),
            history = history.map {
                if (it.session == item.session) it.copy(volume = it.volume + bytes, watched = it.watched + duration) else it
            },
        )
    }
}

@Serializable
internal data class UsageLedger(
    val baseline: Reading? = null,
    val since: String? = null,
    val app: Map<String, Volume> = emptyMap(),
    val profiles: Map<String, ProfileUsage> = emptyMap(),
    val undated: Volume = Volume(),
    val sequence: Long = 0,
    val openOwners: Set<String> = emptySet(),
) {
    fun profile(owner: String) = profiles[owner] ?: ProfileUsage()
    fun update(owner: String, change: (ProfileUsage) -> ProfileUsage) =
        copy(profiles = profiles + (owner to change(profile(owner))))
    // The snapshot contains totals and pending visits together. On restart it is
    // already committed, so no attempt is replayed from the previous process.
    fun recovered(): UsageLedger = copy(openOwners = emptySet(), profiles = profiles.mapValues { (owner, value) ->
        if (owner in openOwners) value.copy(interrupted = true) else value
    })

    fun sample(reading: Reading): UsageLedger {
        val delta = reading.delta(baseline)
        if (baseline != null && (reading.day != baseline.day || reading.zone != baseline.zone)) {
            return copy(baseline = reading, undated = undated + delta,
                app = app + (reading.day to (app[reading.day] ?: Volume()).copy(gap = true)))
        }
        if (baseline != null && !delta.gap && delta.total == 0L && reading.network == baseline.network &&
            app[reading.day]?.known == true) return this
        val data = if (baseline == null) app else app + (reading.day to ((app[reading.day] ?: Volume()) + delta))
        return copy(baseline = reading, since = since ?: reading.day, app = data)
    }
}

internal fun Map<String, Volume>.sumPeriod(start: String, end: String) =
    filterKeys { it in start..end }.values.fold(Volume(), Volume::plus)


/** High-water marks are per engine route. Replayed or late smaller counters add no bytes. */
internal class PayloadCounter {
    private val seen = mutableMapOf<String, Long>()
    private val shared = mutableSetOf<String>()
    @Synchronized fun accept(route: String, cumulative: Long, exclusive: Boolean): Long {
        val previous = seen[route] ?: 0L
        if (cumulative < previous) return 0
        seen[route] = cumulative
        // The first exclusive sample after overlap is a new baseline, since
        // its delta still spans an interval with more than one active torrent.
        if (!exclusive) {
            shared.add(route)
            return 0
        }
        return if (shared.remove(route)) 0 else cumulative - previous
    }
}
