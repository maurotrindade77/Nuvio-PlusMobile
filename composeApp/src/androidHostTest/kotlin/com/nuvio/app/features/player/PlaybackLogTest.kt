package com.nuvio.app.features.player

import android.app.Application
import com.nuvio.app.Visit
import com.nuvio.app.playbackOwner
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaybackLogTest {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val writes = mutableListOf<PlaybackLog>()
    private var time = 0L
    private var received = 70L
    private val item = Visit(UUID.randomUUID().toString(), "private-key", "private-title", "private-addon", "Filmes", 1)
    private fun recorder() =
        PlaybackLogRecorder(item, { received }, worker, { true }, { time }) { writes.add(it) }

    @AfterTest fun stop() { worker.shutdownNow() }

    private fun finalRecord(journal: PlaybackLogRecorder): PlaybackLog {
        journal.close()
        worker.submit {}.get(5, TimeUnit.SECONDS)
        return writes.last()
    }

    @Test fun hevcFailureRemainsOnItsAttemptAfterTransferAndReload() {
        val journal = recorder()
        val row = PlaybackAttemptTrace.Attempt("Media3", "local", 0, false) { time }
        row.log = journal.begin("Media3", "https://site.invalid/secret", "HTTPS")
        val initial = HevcReport(2,150,"H","c2.android.hevc.decoder",1920,1080,24,
            false,1,0,null,null,null,HevcAction.PLAYING)
        val failed = initial.copy(error = 4003, support = 3, action = HevcAction.EXHAUSTED)
        row.hevc(initial)
        row.hevc(failed)
        row.hevc(initial)
        row.finish()
        journal.begin("libmpv", "https://site.invalid/secret", "HTTPS")
        row.hevc(initial)
        assertEquals(failed, row.summary().hevc)
        val result = finalRecord(journal)
        val persisted = assertNotNull(PlaybackLogHistory.updated(emptyList(),result,result.started))
        assertFalse(persisted.decodeToString().contains("secret"))
        val loaded = PlaybackLogHistory.read(persisted,result.started).single()
        assertEquals(failed, loaded.attempts.first().hevc)
        assertNull(loaded.attempts.last().hevc)
    }

    @Test fun shortTraceDeduplicationDoesNotConcealHttpBurstsOrLeakDetails() = runBlocking {
        val log = recorder()
        val secret = "https://private.example/key.m3u8?token=private"
        val attempt = PlaybackAttemptTrace.Attempt("Media3", "private-profile", 0, false) { time }
        attempt.log = log.begin("Media3", secret, "HTTPS")
        attempt.record(PlaybackTraceEvent.DNS_END, detail = "DoH • private", elapsedMs = 3)
        attempt.record(PlaybackTraceEvent.DECODER, detail = "c2.private • video/avc • private")
        attempt.record(PlaybackTraceEvent.RESPONSE, detail = "HTTP 200 • manifesto")
        attempt.record(PlaybackTraceEvent.RESPONSE, detail = "HTTP 302 • private")
        assertTrue(log.mark())
        repeat(150) {
            attempt.record(PlaybackTraceEvent.RESPONSE, detail = "HTTP 404 • segmento")
        }
        attempt.record(PlaybackTraceEvent.ERROR, detail = secret)
        attempt.finish()
        attempt.record(PlaybackTraceEvent.RESPONSE, detail = "HTTP 503 • manifesto")
        val result = finalRecord(log)
        assertEquals(1, attempt.summary().samples.count { it.event == PlaybackTraceEvent.RESPONSE })
        assertEquals(152, result.totals.responses)
        assertEquals(150, result.totals.misses)
        assertEquals(1, result.totals.redirects)
        assertEquals(1, result.totals.errors)
        assertTrue(result.facts.any { it.mark })
        assertEquals(96, result.facts.size)
        assertTrue(result.omitted > 0)
        val only = result.attempts.single()
        assertEquals("HLS", only.protocol)
        assertEquals("DoH", only.observed)
        assertEquals(3L, only.lookupMs)
        assertEquals("video/avc", only.mime)
        assertEquals("Codec2", only.decoder)
        val json = Json.encodeToString(result)
        assertFalse(json.contains("private"))
        assertFalse(json.contains("token"))
        assertFalse(json.contains("https:"))
    }

    @Test fun manualMarkRetainsThirtySecondsOnEachSideAndPreservesMissingAudio() = runBlocking {
        val log = recorder()
        log.begin("libmpv", "https://example.com", "HTTPS")
        for (second in 0..80) {
            time = second * 1000L
            received += 1000L
            log.observe(PlayerPlaybackSnapshot(isLive = true, isPlaying = true, isLoading = false, renderedFrames = second * 25,
                positionMs = time, bufferedPositionMs = time + 9000, audioPtsMs = time), 1)
            if (second == 40) assertTrue(log.mark())
        }
        val result = finalRecord(log)
        assertTrue(writes.first().contextPending)
        assertFalse(result.contextPending)
        assertEquals(61, result.samples.size)
        assertEquals(10_000L, result.samples.first().at)
        assertEquals(70_000L, result.samples.last().at)
        assertEquals(9000L, result.samples.first().ahead)
        assertNull(result.samples.first().audio)
        assertEquals(70_000L, result.samples.last().audioPts)
        assertEquals(81_000L, result.received)
        assertTrue(result.totals.played in 79000..80000)
        assertEquals("LIVE", result.kind)
        assertFalse(log.mark())
    }

    @Test fun switchDoesNotMergeWaitsOrAcceptOldCallbacks() {
        val log = recorder()
        val old = log.begin("Media3", "", "HTTPS")!!
        old.record(PlaybackTraceEvent.BUFFERING, null, null)
        time = 2500
        val latest = log.begin("libmpv", "", "HTTPS")!!
        old.finish()
        old.failed(false)
        old.record(PlaybackTraceEvent.ERROR, null, null)
        time = 3000
        log.tracks(2, 1, 3, 0)
        log.live(LiveTraceEvent.LookupScheduled, 2500, null, 11500)
        log.live(LiveTraceEvent.LookupDeferred, null, 503, null)
        log.live(LiveTraceEvent.ManifestReady, 1850, null, null)
        latest.failed(true)
        latest.failed(false)
        latest.record(PlaybackTraceEvent.FIRST_FRAME, null, null)
        latest.record(PlaybackTraceEvent.SOURCE_CONFIRMED, null, null)
        val result = finalRecord(log)
        assertEquals(listOf("Media3", "MPV"), result.attempts.map { it.engine })
        assertEquals(2500, result.totals.waited)
        assertEquals(500, result.attempts.last().firstFrame)
        assertEquals(0, result.totals.errors)
        assertEquals(3, result.attempts.last().subtitles)
        assertEquals(1, result.attempts.last().selectedAudio)
        assertEquals(503, result.facts.single { it.live == LiveTraceEvent.LookupDeferred }.status)
        assertEquals(11500L, result.facts.single { it.live == LiveTraceEvent.LookupScheduled }.ahead)
        assertEquals(1, result.totals.changes)
        assertEquals(1, result.totals.cancelled)
        assertEquals(1, result.totals.failures)
    }

    @Test fun capsSamplesAndAttemptsButPreservesAggregateCounters() {
        val log = recorder()
        repeat(15) { n ->
            log.begin("Media3", "", "HTTP")!!.record(PlaybackTraceEvent.RESPONSE, "HTTP 404 • manifesto", null)
            repeat(20) {
                time += 1000
                log.observe(PlayerPlaybackSnapshot(), n)
            }
        }
        val result = finalRecord(log)
        assertEquals(15, result.totals.preparations)
        assertEquals(15, result.totals.misses)
        assertEquals(12, result.attempts.size)
        assertEquals(128, result.samples.size)
        assertTrue(result.omitted >= 175)
    }

    @Test fun historyCapsAgeCountAndUtf8BytesAndRejectsStaleUpdates() {
        val log = recorder()
        log.begin("Media3", "", "HTTPS")
        val base = finalRecord(log)
        val now = base.started
        val history = PlaybackLogHistory
        val previous = (1..5).map { base.copy(id = it.toString(), started = now - it) }
        val data = history.updated(previous, base, now)!!
        assertEquals(listOf(base.id, "1", "2", "3", "4"), history.read(data, now).map { it.id })
        assertTrue(history.read(data, now + history.TTL).isEmpty())
        assertNull(history.updated(listOf(base), base.copy(sequence = 5), now))
        assertNull(history.updated(listOf(base.copy(closed = false)), base.copy(sequence = 0), now))
        assertNull(history.updated(previous, base.copy(version = "ç".repeat(135000)), now))
        val large = base.copy(version = "ç".repeat(48000))
        val reduced = history.updated(previous.map { it.copy(version = large.version) }, large, now)!!
        assertTrue(reduced.size <= history.MAX_BYTES)
        assertEquals(2, history.read(reduced, now).size)
        assertTrue(history.read("broken".encodeToByteArray(), now).isEmpty())
        assertTrue(history.read(ByteArray(history.MAX_BYTES + 1), now).isEmpty())
    }

    @Test fun channelAndHandlesKeepOneJournalThroughEngineChanges() = runBlocking {
        val previous = com.nuvio.app.mobilePlayback
        val owner = playbackOwner()
        PlaybackLogs.initialize(RuntimeEnvironment.getApplication())
        try {
            assertTrue(PlaybackLogs.clearFor(owner))
            com.nuvio.app.mobilePlayback = com.nuvio.app.MobileUsage
            val channel = LivePlaybackChannel(com.nuvio.app.features.profiles.ProfileRepository.activeProfileId)
            val journal = assertNotNull(channel.journal)
            val first = PlaybackTraceHandle()
            first.start("Media3", channel, "https://private.example/live.m3u8?token=private")
            first.record(PlaybackTraceEvent.FIRST_FRAME)
            assertTrue(journal.mark())
            val second = PlaybackTraceHandle()
            second.start("libmpv", channel, "https://private.example/video.mpd")
            first.record(PlaybackTraceEvent.ERROR)
            first.finish()
            second.record(PlaybackTraceEvent.RESPONSE, detail = "HTTP 404 • segmento")
            second.finish()
            journal.close()
            val result = PlaybackLogs.recent(owner)!!.single()
            assertEquals(listOf("HLS", "DASH"), result.attempts.map { it.protocol })
            assertEquals(1, result.totals.marks)
            assertEquals(1, result.totals.misses)
            assertEquals(0, result.totals.errors)
            assertFalse(Json.encodeToString(result).contains("private"))
        } finally {
            com.nuvio.app.mobilePlayback = previous
            PlaybackLogs.clearFor(owner)
        }
    }

    @Test fun clearingOneProfileInvalidatesQueuedWorkEvenAfterReopening() = runBlocking {
        PlaybackLogs.initialize(RuntimeEnvironment.getApplication())
        val owner = playbackOwner()
        val other = "b".repeat(64)
        val first = PlaybackLogs.open(owner, item, null)
        val second = PlaybackLogs.open(other, item, null)
        assertTrue(first.mark())
        assertTrue(second.mark())
        assertTrue(PlaybackLogs.recent(other).orEmpty().isEmpty())
        assertFalse(PlaybackLogs.clearFor(other))
        assertTrue(PlaybackLogs.clearFor(owner))
        assertTrue(PlaybackLogs.recent(owner)!!.isEmpty())
        val replacement = PlaybackLogs.open(owner, null, null)
        assertTrue(replacement.mark())
        assertFalse(first.mark())
        first.close()
        assertTrue(second.mark())
        second.close()
        replacement.close()
        val saved = PlaybackLogs.recent(owner)!!.single()
        assertTrue(saved.closed)
        assertNull(saved.visit)
        assertTrue(PlaybackLogs.delete(other).await())
        assertTrue(PlaybackLogs.clearFor(owner))
    }
}
