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
import com.nuvio.app.features.player.PlaybackLogs
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.watchprogress.WatchProgressPlaybackSession
import java.io.File
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
    val storageUnavailable = MutableStateFlow(false)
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
    private val pendingFlush = AtomicBoolean()
    private val torrentOwners = java.util.concurrent.ConcurrentHashMap<Long, Session>()
    private val pendingBytes = AtomicLong()
    @Volatile private var testMeterOff = false
    override fun rating(season: Int, number: Int, provider: String?, byId: Boolean) {
        record { "rating season=$season episode=$number provider=$provider hasId=$byId" }
    }
    @Volatile private var trace = false
    private fun record(message: () -> String) {
        if (trace) android.util.Log.i("NuvioUsage", "t=${SystemClock.elapsedRealtime()} ${message()}")
    }
    private var lastSaved: UsageLedger? = null

    fun initialize(app: Context) {
        context = app
        PlaybackLogs.initialize(app)
        mobilePlayback = this
        worker.execute {
            file = AtomicFile(File(app.noBackupFilesDir, "mobile-usage.json"))
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
                ledger = runCatching { Json.decodeFromString<UsageLedger>(file.readFully().decodeToString()) }
                    .getOrElse {
                        // Preserve unreadable data for recovery and resume collection in a separate file.
                        file = AtomicFile(File(app.noBackupFilesDir, "mobile-usage-recovered.json"))
                        runCatching { Json.decodeFromString<UsageLedger>(file.readFully().decodeToString()) }
                            .getOrElse { UsageLedger() }
                    }
            }
            trace = File(app.noBackupFilesDir, "usage-trace-enabled").exists() &&
                (android.os.Build.MODEL.contains("sdk", ignoreCase = true) || android.os.Build.HARDWARE.startsWith("ranchu"))
            testMeterOff = trace && File(app.noBackupFilesDir, "usage-test-paused").exists()
            ledger = ledger.recovered()
            ready = true
            save()
        }
        worker.scheduleWithFixedDelay({
            if (foreground || synchronized(visits) { visits.values.any { it.dirty() } }) save()
        }, 2, 2, TimeUnit.SECONDS)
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

    private fun requestFlush() {
        if (pendingFlush.compareAndSet(false, true)) worker.schedule({
            pendingFlush.set(false)
            save()
        }, 160, TimeUnit.MILLISECONDS)
    }

    fun torrentSample(id: Long, down: Long, up: Long, exclusive: Boolean) {
        torrentOwners[id]?.torrent(id, down, up, exclusive)
    }

    // Every write, including the UID reference, pending attempts and both lists, is serialized here.
    private fun save() {
        if (!ready || testMeterOff) return
        runCatching {
            pendingBytes.set(0)
            val reading = read()
            ledger = ledger.sample(reading)
            val active = synchronized(visits) { visits.values.toList() }
            for (session in active) session.drain(reading.day)
            val activeOwners = active.filter { !it.closed && !it.deleted }.mapTo(mutableSetOf()) { it.owner }
            var snapshot = ledger.copy(openOwners = activeOwners)
            for (session in active) session.unconfirmed.forEach { (day, bytes) ->
                snapshot = snapshot.update(session.owner) { profile ->
                    profile.copy(pending = profile.pending + (day to ((profile.pending[day] ?: Volume()) + bytes)))
                }
            }
            // Never publish an uncommitted baseline if the disk is temporarily unavailable.
            if (snapshot == lastSaved) return
            snapshot = snapshot.copy(sequence = ledger.sequence + 1)
            val encoded = Json.encodeToString(snapshot).encodeToByteArray()
            val output = file.startWrite()
            try {
                output.write(encoded)
                file.finishWrite(output)
                check(file.readFully().contentEquals(encoded))
                ledger = ledger.copy(sequence = snapshot.sequence)
                if (trace) active.forEach { session ->
                    val observed = snapshot.profile(session.owner).history.firstOrNull { it.session == session.item.session }
                    record { "readback visit=${session.item.session} seq=${snapshot.sequence} E=${observed?.volume?.rx} closed=${session.closed}" }
                }
                record { "commit seq=${snapshot.sequence} bytes=${encoded.size} active=${activeOwners.size}" }
                storageUnavailable.value = false
                lastSaved = snapshot
                data.value = snapshot
            } catch (error: Exception) {
                runCatching { file.failWrite(output) }
                throw error
            }
        }.onFailure {
            storageUnavailable.value = true
            android.util.Log.w("Usage", "Measurement temporarily unavailable")
        }
    }

    fun favorite(owner: String, channel: TvChannel, selected: Boolean) = worker.execute {
        ledger = ledger.update(owner) { it.star(channel.copy(time = System.currentTimeMillis()), selected) }
        save()
    }

    override fun startLog(profileId: Int, usage: PlaybackUsage?) =
        (usage as? Session).let { session ->
            val owner = playbackOwner(profileId)
            if (owner != playbackOwner() || session != null && session.owner != owner) null
            else PlaybackLogs.open(owner, session?.item, session?.let { it::received })
        }

    fun currentTransport() = if (AppDns.networkChanges.value.toLong() == lastNetworkChange) network else 0

    private val titleFilters get() = context.getSharedPreferences("nuvio_title_filters", Context.MODE_PRIVATE)

    override fun readTitleFilter(key: String): String? = titleFilters.getString(key, null)

    override fun writeTitleFilter(key: String, payload: String?) {
        if (key.startsWith(playbackOwner() + ".")) titleFilters.edit().putString(key, payload).apply()
    }

    override fun delete(owner: String) {
        val filters = titleFilters
        val editor = filters.edit()
        filters.all.keys.filter { it.startsWith("$owner.") }.forEach { editor.remove(it) }
        editor.apply()
        PlaybackLogs.delete(owner)
        worker.execute {
            synchronized(visits) { visits.values.filter { it.owner == owner }.forEach { it.reset() } }
            ledger = ledger.copy(profiles = ledger.profiles - owner)
            save()
        }
    }

    fun clear(owner: String, target: String) = worker.execute {
        save()
        synchronized(visits) {
            visits.values.filter { it.owner == owner }.forEach {
                if (target == "recent") it.hideRecent = true
                if (target == "history") it.hideHistory = true
            }
        }
        when (target) {
            "app" -> ledger = ledger.copy(app = emptyMap(), baseline = null, since = null, undated = Volume())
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
        if (testMeterOff || media.profileId != ProfileRepository.activeProfileId) return null
        val owner = playbackOwner()
        val channel = if (media.parentMetaType == "tv" && media.parentMetaId.startsWith(LIVE_PREFIX)) {
            val parts = media.parentMetaId.removePrefix(LIVE_PREFIX).split(':', limit = 3)
            val resolver = parts.first()
            val origin = parts.getOrNull(1) ?: resolver
            val addon = AddonRepository.uiState.value.addons.firstOrNull {
                it.isActive && it.tvOrigin() == resolver && it.streamAddonInstanceId(it.manifest!!.id) == media.providerAddonId
            } ?: return null
            if (!safeTvId(media.videoId)) return null
            val channelId = parts.getOrNull(2) ?: media.videoId
            if (!safeTvId(channelId)) return null
            val catalog = AddonRepository.uiState.value.addons.firstOrNull { it.isActive && it.tvOrigin() == origin }
                ?: return null
            TvChannel(origin, channelId, safeLabel(media.title), safeLabel(catalog.displayTitle), videoId = media.videoId)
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
            }.also { it.attach() }
        }
    }

    private enum class Phase { ACTIVE, FINISHING, CLOSED }

    private fun retire(session: Session) {
        // Keep the visit reachable across surface recreation. Never evict an open
        // transport to make room for another player, regardless of the list size.
        worker.schedule({
            synchronized(visits) {
                if (!session.closed) return@synchronized
                if (session.dirty()) {
                    retire(session)
                    return@synchronized
                }
                if (!visits.entries.removeAll { it.value === session }) return@synchronized
                torrentOwners.entries.removeAll { it.value === session }
                session.archive()
            }
            save()
        }, 30, TimeUnit.SECONDS)
    }

    private class Session(
        val owner: String, val item: Visit, val channel: TvChannel?, val local: Boolean,
    ) : PlaybackUsage {
        private var counters = Array(6) { AtomicLong() }
        private val requests = AtomicInteger()
        private val accepted = AtomicLong()
        fun received() = accepted.get()
        private val completed = AtomicLong()
        private val handles = AtomicInteger()
        @Volatile private var phase = Phase.ACTIVE
        val closed get() = phase == Phase.CLOSED
        @Volatile var deleted = false
        var hideRecent = false
        var hideHistory = false
        private var dayEnds = nextMidnight(item.started)
        private val priorDays = mutableMapOf<String, Array<AtomicLong>>()

        @Synchronized fun attach() {
            handles.incrementAndGet()
            phase = Phase.ACTIVE
            requestFlush()
        }

        @Synchronized override fun finish() {
            if (handles.decrementAndGet() > 0) return
            phase = Phase.FINISHING
            worker.execute { closeIfIdle(); save() }
        }

        @Synchronized private fun closeIfIdle() {
            if (phase == Phase.FINISHING && handles.get() == 0 && requests.get() == 0) {
                phase = Phase.CLOSED
                record { "end visit=${item.session} C=${completed.get()} D=${accepted.get()}" }
                retire(this)
            }
        }

        override fun openBody(): (Long, String?) -> Unit {
            requests.incrementAndGet()
            return { count, requestId ->
                completed.addAndGet(count)
                record { "body visit=${item.session} request=${requestId ?: 0} C=$count D=${accepted.get()}" }
                if (requests.decrementAndGet() == 0) {
                    if (phase == Phase.FINISHING) worker.execute { closeIfIdle(); save() }
                    else requestFlush()
                }
            }
        }

        private fun nextMidnight(now: Long) = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DATE, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        private val elapsed = AtomicLong()
        val unconfirmed = mutableMapOf<String, Volume>()
        private var promoted = false
        private val payload = PayloadCounter()
        private val sent = PayloadCounter()
        @Volatile private var torrentMeasured = false
        @Volatile private var partial = false
        private val clock = PlaybackClock()
        private var lastDay = civilDay(item.started)
        @Volatile private var confirmed = false

        @Synchronized private fun count(bytes: Long, outgoing: Boolean) {
            if (deleted || bytes <= 0) return
            val now = System.currentTimeMillis()
            if (now >= dayEnds || now < dayEnds - 25 * 3600000L) {
                priorDays[lastDay] = counters
                lastDay = civilDay(now)
                counters = priorDays.remove(lastDay) ?: Array(6) { AtomicLong() }
                dayEnds = nextMidnight(now)
                requestFlush()
            }
            val transport = if (AppDns.networkChanges.value.toLong() == lastNetworkChange) network else 0
            counters[transport + if (outgoing) 3 else 0].addAndGet(bytes)
            if (!outgoing) {
                val total = accepted.addAndGet(bytes)
                // Only an opted-in emulator emits checkpoints. The external
                // log reader can bound uncommitted reads even after process death.
                if (trace && (total - bytes) / 131072 != total / 131072) {
                    record { "progress visit=${item.session} D=$total" }
                }
            }
            if (pendingBytes.addAndGet(bytes) >= 512 * 1024) requestFlush()
        }

        override fun receive(bytes: Long) = count(bytes, false)

        private fun bind(generation: Long) {
            if (!closed && !deleted) torrentOwners.putIfAbsent(generation, this)
        }

        override fun torrent(generation: Long, received: Long, uploaded: Long, exclusive: Boolean) {
            bind(generation)
            if (deleted || torrentOwners[generation] !== this) return
            val key = generation.toString()
            val bytes = payload.accept(key, received, exclusive)
            val outgoing = sent.accept(key, uploaded, exclusive)
            if (!exclusive) partial = true
            if (exclusive) torrentMeasured = true
            receive(bytes)
            count(outgoing, true)
        }

        override fun observe(snapshot: PlayerPlaybackSnapshot, generation: Any) {
            if (deleted || closed) return
            val delta = clock.advance(snapshot, generation, SystemClock.elapsedRealtime())
            if (delta == 0L) return
            elapsed.addAndGet(delta)
            if (!confirmed && playbackOwner() == owner) {
                confirmed = true
                flush()
            }
        }

        override fun flush() = MobileUsage.flush()
        @Synchronized fun dirty() = elapsed.get() > 0 || priorDays.isNotEmpty() || counters.any { it.get() > 0 }
        @Synchronized fun reset() {
            deleted = true
            priorDays.clear()
            unconfirmed.clear()
            elapsed.set(0)
            counters.forEach { it.set(0) }
        }

        fun archive() {
            unconfirmed.forEach { (day, bytes) ->
                ledger = ledger.update(owner) { it.copy(pending = it.pending + (day to ((it.pending[day] ?: Volume()) + bytes))) }
            }
        }

        fun drain(today: String) {
            if (deleted) return
            val buckets = synchronized(this) {
                val result = priorDays.toMutableMap()
                priorDays.clear()
                result[lastDay] = counters
                counters = Array(6) { AtomicLong() }
                if (today != lastDay) {
                    lastDay = today
                    dayEnds = nextMidnight(System.currentTimeMillis())
                }
                result
            }
            for ((day, bucket) in buckets) applyDay(day, bucket, if (day == buckets.keys.last()) elapsed.getAndSet(0) else 0L)
        }

        private fun applyDay(day: String, counters: Array<AtomicLong>, time: Long) {
            val unknown = counters[0].getAndSet(0)
            val wifi = counters[1].getAndSet(0)
            val mobile = counters[2].getAndSet(0)
            val count = unknown + wifi + mobile
            val unknownTx = counters[3].getAndSet(0)
            val wifiTx = counters[4].getAndSet(0)
            val mobileTx = counters[5].getAndSet(0)
            val outgoing = unknownTx + wifiTx + mobileTx
            if (time == 0L && count == 0L && outgoing == 0L && (promoted || !confirmed)) return
            val bytes = Volume(
                rx = if (local || torrentMeasured || count > 0) count else null,
                tx = if (torrentMeasured || local && count == 0L) outgoing else null,
                gap = partial,
                wifi = wifi + wifiTx, mobile = mobile + mobileTx, unknown = unknown + unknownTx,
            )
            if (!promoted) {
                unconfirmed[day] = (unconfirmed[day] ?: Volume()) + bytes
                if (!confirmed) return
                promoted = true
                ledger = ledger.update(owner) { profile ->
                    var updated = profile.confirm(item, channel?.takeUnless { hideRecent }?.copy(time = item.started), !hideHistory)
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


internal class PlaybackClock {
    private var previous: PlayerPlaybackSnapshot? = null
    private var engine: Any? = null
    private var observedAt = 0L

    fun advance(snapshot: PlayerPlaybackSnapshot, generation: Any, now: Long): Long {
        val last = previous
        val delta = now - observedAt
        val same = engine == generation
        previous = snapshot
        engine = generation
        observedAt = now
        if (last == null || !same || delta !in 1..5000 || !last.isPlaying || !snapshot.isPlaying ||
            last.isLoading || snapshot.isLoading || snapshot.sourceInterrupted) return 0L
        val progress = snapshot.positionMs - last.positionMs
        if (progress <= 0 || progress > delta * snapshot.playbackSpeed + 1200) return 0L
        val video = snapshot.renderedFrames > maxOf(0, last.renderedFrames) ||
            (snapshot.estimatedFrame ?: 0) > (last.estimatedFrame ?: 0)
        val sound = snapshot.renderedAudio > maxOf(0, last.renderedAudio) ||
            (snapshot.audioPtsMs ?: 0) > (last.audioPtsMs ?: 0)
        if (!video || !sound && (snapshot.renderedAudio >= 0 || snapshot.audioPtsMs != null || last.audioPtsMs != null)) return 0L
        return delta
    }
}
