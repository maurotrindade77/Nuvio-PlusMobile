package com.nuvio.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import androidx.compose.runtime.Composable
import com.nuvio.app.core.network.AppDns
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession
import java.io.File
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal fun safeLabel(value: String): String =
    value.take(120).takeUnless { it.contains("://") || it.contains("magnet:") ||
        Regex("(?i)(token|password|key)=|[a-f0-9]{40}").containsMatchIn(it) }.orEmpty()

internal fun safeTvId(id: String) = id.isNotBlank() && id.length <= 200 &&
    !id.contains("://") && id.none { it in "?&/=#" } && safeLabel(id).isNotEmpty()

internal object MobileUsage : MobilePlayback {
    val data = MutableStateFlow(UsageLedger())
    private lateinit var context: Context
    private lateinit var file: AtomicFile
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val visits = LinkedHashMap<String, Session>()
    private var ledger = UsageLedger()
    private var generation = -1L
    @Volatile private var network = 0
    @Volatile private var lastNetworkChange = -1L
    @Volatile var foreground = false
    private var ready = false

    fun initialize(app: Context) {
        context = app
        mobilePlayback = this
        worker.execute {
            file = AtomicFile(File(app.noBackupFilesDir, "mobile-usage.json"))
            if (file.baseFile.exists()) {
                ledger = runCatching { Json.decodeFromString<UsageLedger>(file.readFully().decodeToString()) }
                    .getOrNull() ?: return@execute
            }
            ready = true
            save()
        }
        worker.scheduleWithFixedDelay({
            if (foreground || synchronized(visits) { visits.values.any { it.dirty() } }) save()
        }, 5, 5, TimeUnit.SECONDS)
    }

    private fun read(): Reading {
        val uid = Process.myUid()
        val now = System.currentTimeMillis()
        val change = AppDns.networkChanges.value.toLong()
        val mode = runCatching {
            val service = context.getSystemService(ConnectivityManager::class.java)!!
            val caps = service.getNetworkCapabilities(service.activeNetwork) ?: return@runCatching 0
            val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val mobile = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || wifi == mobile -> 0
                wifi -> 1
                else -> 2
            }
        }.getOrDefault(0)
        network = mode
        lastNetworkChange = change
        val boot = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }.getOrDefault(-1)
        val stable = if (generation == change) mode else 0
        generation = change
        return Reading(boot, uid, now, SystemClock.elapsedRealtime(), civilDay(now),
            TrafficStats.getUidRxBytes(uid), TrafficStats.getUidTxBytes(uid), stable, TimeZone.getDefault().id)
    }

    fun flush() = worker.execute { save() }

    // Every write, including the UID reference, pending attempts and both lists, is serialized here.
    private fun save() {
        if (!ready) return
        runCatching {
            val reading = read()
            ledger = ledger.sample(reading)
            val active = synchronized(visits) { visits.values.toList() }
            for (session in active) session.drain(reading.day)
            var snapshot = ledger
            for (session in active) session.unconfirmed.forEach { (day, bytes) ->
                snapshot = snapshot.update(session.owner) { profile ->
                    profile.copy(pending = profile.pending + (day to ((profile.pending[day] ?: Volume()) + bytes)))
                }
            }
            data.value = snapshot
            val encoded = Json.encodeToString(snapshot).encodeToByteArray()
            val output = file.startWrite()
            try {
                output.write(encoded)
                file.finishWrite(output)
            } catch (error: Exception) {
                file.failWrite(output)
                throw error
            }
        }.onFailure { android.util.Log.w("Usage", "Measurement temporarily unavailable") }
    }

    fun favorite(owner: String, channel: TvChannel, selected: Boolean) = worker.execute {
        ledger = ledger.update(owner) { it.star(channel.copy(time = System.currentTimeMillis()), selected) }
        save()
    }

    fun clear(owner: String, target: String) = worker.execute {
        save()
        when (target) {
            "app" -> ledger = ledger.copy(app = emptyMap(), baseline = null, since = null)
            "recent" -> ledger = ledger.update(owner) { it.copy(recent = emptyList()) }
            "history" -> ledger = ledger.update(owner) { it.copy(history = emptyList()) }
            "profile" -> {
                synchronized(visits) { visits.values.filter { it.owner == owner }.forEach { it.reset() } }
                ledger = ledger.update(owner) { ProfileUsage(stars = it.stars, recent = it.recent) }
            }
        }
        save()
    }

    @Composable
    override fun Channels(open: (MetaPreview) -> Unit, manage: () -> Unit) = TvScreen(open, manage)

    override fun start(launch: Long?, media: WatchProgressPlaybackSession, local: Boolean): PlaybackUsage? {
        if (media.profileId != ProfileRepository.activeProfileId) return null
        val owner = playbackOwner()
        val channel = if (media.parentMetaType == "tv" && media.parentMetaId.startsWith(LIVE_PREFIX)) {
            val origin = media.parentMetaId.removePrefix(LIVE_PREFIX)
            val addon = AddonRepository.uiState.value.addons.firstOrNull {
                it.isActive && it.tvOrigin() == origin && it.streamAddonInstanceId(it.manifest!!.id) == media.providerAddonId
            } ?: return null
            if (!safeTvId(media.videoId)) return null
            TvChannel(origin, media.videoId, safeLabel(media.title), safeLabel(addon.displayTitle))
        } else null
        val kind = when {
            channel != null -> "Canais"
            media.episodeNumber != null -> "Episódios"
            media.parentMetaType == "movie" -> "Filmes"
            else -> return null
        }
        val suffix = if (media.episodeNumber != null) " · T${media.seasonNumber} E${media.episodeNumber}" else ""
        val key = opaque(channel?.key ?: "$kind:${media.parentMetaId}$suffix")
        val id = "$owner:${launch ?: UUID.randomUUID()}:$key"
        return synchronized(visits) {
            visits.getOrPut(id) {
                val visit = Visit(UUID.randomUUID().toString(), key, safeLabel(media.title) + suffix,
                    channel?.provider ?: safeLabel(media.providerName.orEmpty()), kind, System.currentTimeMillis())
                Session(owner, visit, channel, local)
            }.also {
                if (visits.size > 16) worker.execute {
                    save()
                    synchronized(visits) {
                        while (visits.size > 16) {
                            val old = visits.remove(visits.keys.first()) ?: break
                            old.archive()
                        }
                    }
                }
            }
        }
    }

    private class Session(
        val owner: String, val item: Visit, val channel: TvChannel?, val local: Boolean,
    ) : PlaybackUsage {
        private val counters = Array(3) { AtomicLong() }
        private val elapsed = AtomicLong()
        val unconfirmed = mutableMapOf<String, Volume>()
        private var promoted = false
        private val payload = PayloadCounter()
        private var previous: PlayerPlaybackSnapshot? = null
        private var engine: Any? = null
        private var observedAt = 0L
        private var lastDay = civilDay(item.started)
        @Volatile private var confirmed = false

        override fun receive(bytes: Long) {
            val transport = if (AppDns.networkChanges.value.toLong() == lastNetworkChange) network else 0
            if (bytes > 0) counters[transport].addAndGet(bytes)
        }

        override fun torrent(route: String, received: Long, exclusive: Boolean) {
            receive(payload.accept(route, received, exclusive))
        }

        override fun observe(snapshot: PlayerPlaybackSnapshot, generation: Any) {
            val now = SystemClock.elapsedRealtime()
            val last = previous
            val delta = now - observedAt
            val same = engine == generation
            previous = snapshot
            engine = generation
            observedAt = now
            if (last == null || !same || delta !in 1..5000 || !last.isPlaying || !snapshot.isPlaying ||
                last.isLoading || snapshot.isLoading || snapshot.sourceInterrupted) return
            val progress = snapshot.positionMs - last.positionMs
            if (progress <= 0 || progress > delta * snapshot.playbackSpeed + 1200) return
            val video = snapshot.renderedFrames > maxOf(0, last.renderedFrames) ||
                (snapshot.estimatedFrame ?: 0) > (last.estimatedFrame ?: 0)
            val sound = snapshot.renderedAudio > maxOf(0, last.renderedAudio) ||
                (snapshot.audioPtsMs ?: 0) > (last.audioPtsMs ?: 0)
            if (!video || !sound && (snapshot.renderedAudio >= 0 || snapshot.audioPtsMs != null)) return
            elapsed.addAndGet(delta)
            if (!confirmed && playbackOwner() == owner) {
                confirmed = true
                flush()
            }
        }

        override fun flush() = MobileUsage.flush()
        fun dirty() = elapsed.get() > 0 || counters.any { it.get() > 0 }
        fun reset() {
            unconfirmed.clear()
            elapsed.set(0)
            counters.forEach { it.set(0) }
        }

        fun archive() {
            unconfirmed.forEach { (day, bytes) ->
                ledger = ledger.update(owner) { it.copy(pending = it.pending + (day to ((it.pending[day] ?: Volume()) + bytes))) }
            }
        }

        fun drain(day: String) {
            val time = elapsed.getAndSet(0)
            val unknown = counters[0].getAndSet(0)
            val wifi = counters[1].getAndSet(0)
            val mobile = counters[2].getAndSet(0)
            val count = unknown + wifi + mobile
            if (time == 0L && count == 0L && (promoted || !confirmed)) return
            val bytes = Volume(if (local || count > 0) count else null, if (local && count == 0L) 0L else null,
                day != lastDay, wifi, mobile, unknown)
            lastDay = day
            if (!promoted) {
                unconfirmed[day] = (unconfirmed[day] ?: Volume()) + bytes
                if (!confirmed || playbackOwner() != owner) return
                promoted = true
                ledger = ledger.update(owner) { profile ->
                    var updated = profile.confirm(item, channel?.copy(time = System.currentTimeMillis()))
                    for ((date, volume) in unconfirmed) updated = updated.add(item, date, volume, 0)
                    updated
                }
                unconfirmed.clear()
                ledger = ledger.update(owner) { it.add(item, day, Volume(), time) }
            } else {
                ledger = ledger.update(owner) { it.add(item, day, bytes, time) }
            }
        }
    }
}
