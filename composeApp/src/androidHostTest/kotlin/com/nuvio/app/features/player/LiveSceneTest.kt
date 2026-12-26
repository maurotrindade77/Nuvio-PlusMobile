@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsUiState
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LiveSceneTest {
    private val root = "https://fixtures.invalid/"
    private fun list(
        name: String, seconds: Int, count: Int, ranges: Boolean = false,
        stamp: Int = 0, gap: Boolean = false, broken: Boolean = false,
    ): HlsMediaPlaylist {
        val raw = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:6")
            appendLine("#EXT-X-TARGETDURATION:$seconds")
            appendLine("#EXT-X-MEDIA-SEQUENCE:15")
            appendLine("#EXT-X-PROGRAM-DATE-TIME:2026-12-26T12:00:0${stamp}Z")
            repeat(count) { n ->
                if (n == 1 && gap) appendLine("#EXT-X-DISCONTINUITY")
                appendLine("#EXTINF:$seconds,")
                if (ranges) {
                    val length = seconds * 188
                    val extra = if (n == 3 && broken) 188 else 0
                    appendLine("#EXT-X-BYTERANGE:$length@${n * length + extra}")
                    appendLine("$name.ts")
                } else appendLine("$name$n.ts")
            }
        }
        return HlsPlaylistParser().parse(Uri.parse("$root$name.m3u8"), raw.byteInputStream()) as HlsMediaPlaylist
    }

    private fun bytes(n: Int) = ByteArray(188 * (n + 1)) { if (it % 188 == 0) 0x47 else (n + 1).toByte() }

    private fun oldWindow(partial: Boolean = false): HlsSceneWindow.Evidence? {
        val scene = HlsSceneWindow()
        val old = list("a", 3, 10)
        scene.applied(old)
        for (n in 0..2) {
            val b = bytes(n)
            val reader = scene.reader("${root}a$n.ts", b.size.toLong())!!
            reader.accept(b, 0, if (partial && n == 0) b.size - 1 else b.size)
            reader.finish()
        }
        return scene.capture(old, 4100)
    }

    private fun handoff(scene: LiveSceneEvidence?) = LiveHandoff(
        1000L, 25_900L, false, null, 0, emptyList(), true, scene,
    )

    @Test fun regroupedTsUsesOnlyOneNaturalReadAndPreservesTheExactBytes() {
        val proof = assertNotNull(oldWindow())
        val next = list("b", 9, 6)
        val window = HlsSceneWindow()
        window.expect(proof)
        window.applied(next)
        val transfer = handoff(proof)
        assertNull(decideScene(transfer, window, next, 27000, 1100, false))
        val all = bytes(0) + bytes(1) + bytes(2)
        var opens = 0
        var notifications = 0
        window.onMatch = { notifications++ }
        val factory = window.wrap(DataSource.Factory {
            val data = ByteArrayDataSource(all)
            object : DataSource by data {
                override fun open(dataSpec: DataSpec): Long {
                    opens++
                    return data.open(dataSpec)
                }
            }
        })
        val source = factory.createDataSource()
        source.open(DataSpec(Uri.parse("${root}b0.ts")))
        val observed = java.io.ByteArrayOutputStream()
        val piece = ByteArray(106)
        while (true) {
            val count = source.read(piece, 3, 103)
            if (count < 0) break
            observed.write(piece, 3, count)
        }
        source.close()
        assertEquals(1, opens)
        assertEquals(1, notifications)
        assertContentEquals(all, observed.toByteArray())
        assertEquals(SceneDecision(SceneBasis.CONTENT, 4100), decideScene(transfer, window, next, 27000, 1300, false))
        assertNull(window.verified(list("b", 9, 6, stamp = 1)))
        assertNull(window.verified(list("b", 9, 6, gap = true)))
        assertNull(window.verified(list("b", 9, 2)))
        assertEquals(SceneBasis.DEFAULT, decideScene(transfer, window, next, 27000, 14000, true)?.basis)
    }

    @Test fun matchingClockAndSequenceAloneDoNotProveTheScene() {
        assertNull(oldWindow(partial = true))
        val next = list("b", 9, 6)
        val window = HlsSceneWindow()
        val proof = oldWindow()
        window.expect(proof)
        window.applied(next)
        val data = bytes(0) + bytes(1) + bytes(2)
        data[201] = 9
        window.reader("${root}b0.ts", data.size.toLong())!!.apply {
            accept(data, 0, data.size)
            finish()
        }
        assertNull(window.verified(next))
        assertEquals(SceneBasis.DEFAULT, decideScene(handoff(proof), window, next, 27000, 1300, true)?.basis)
        assertNull(window.reader("${root}b0.ts", -1))
        assertNull(window.reader("${root}b0.ts", 188L * 100000))
        assertNull(window.reader("${root}other.ts", 188))
    }

    @Test fun duplicateDestinationsAndLateLoadsAreRejected() {
        val next = list("b", 9, 6)
        val window = HlsSceneWindow()
        window.expect(oldWindow())
        window.applied(next)
        val data = bytes(0) + bytes(1) + bytes(2)
        fun read(i: Int) = window.reader("${root}b$i.ts", data.size.toLong())!!.apply { accept(data, 0, data.size) }
        read(0).finish()
        assertNotNull(window.verified(next))
        read(1).finish()
        assertNull(window.verified(next))
        val pending = read(0)
        window.expect(null)
        pending.finish()
        assertNull(window.verified(next))
    }

    @Test fun matchingByteWindowsRequireThreeConsistentBoundariesAndASafeTail() {
        val scene = HlsSceneWindow()
        val p = list("file", 3, 16, ranges = true)
        val q = list("file", 6, 8, ranges = true)
        val proof = assertNotNull(scene.capture(p, 7100))
        scene.expect(proof)
        assertEquals(SceneDecision(SceneBasis.RANGES, 7100), decideScene(handoff(proof), scene, q, 30000, 1600, false))
        assertEquals(7100L, scene.capture(q, 7100)!!.target(p, null))
        assertNull(scene.verified(list("other", 6, 8, ranges = true)))
        assertNull(scene.verified(list("file", 6, 8, ranges = true, broken = true)))
        assertNull(scene.verified(list("file", 6, 8, ranges = true, stamp = 1)))
        assertNull(scene.capture(p, 45000)!!.target(q, null))
    }

    @Test fun manualReturnRequiresSameOwnerChannelRevisionAndExactlyOneFreshOffer() {
        val url = "${root}a.m3u8"
        val stream = StreamItem(addonName = "TV", addonId = "addon:a", url = url)
        val next = "${root}b.m3u8"
        val previous = LiveSourceReturn("owner", "request", 17, url, stream.addonId, next)
        fun offers(vararg options: StreamItem) = StreamsUiState(requestToken = "request",
            groups = listOf(AddonStreamGroup("TV", stream.addonId, options.toList())))
        assertTrue(previous.current("owner", "request", 17, next))
        assertFalse(previous.current("other", "request", 17, next))
        assertFalse(previous.current("owner", "channel2", 17, next))
        assertFalse(previous.current("owner", "request", 18, next))
        assertFalse(previous.current("owner", "request", 17, url))
        val fresh = stream.copy(title = "Updated response")
        assertSame(fresh, previous.resolve(offers(fresh)) { true })
        assertNull(previous.resolve(offers(fresh)) { false })
        assertNull(previous.resolve(offers(stream, fresh)) { true })
        assertNull(previous.resolve(offers(stream.copy(addonId = "addon:b"))) { true })
        assertNull(previous.resolve(offers(stream).copy(requestToken = "stale")) { true })
        assertNull(previous.resolve(offers(stream.copy(url = "$url?new"))) { true })
        val expired = "$url?expires=1234567890"
        assertNull(LiveSourceReturn("owner", "request", 17, expired, stream.addonId, next)
            .resolve(offers(stream.copy(url = expired))) { true })
    }

    @Test fun lateHandoffCannotCreateAWarningOrOverrideTheCurrentSwitch() {
        val channel = LivePlaybackChannel(1)
        val old = handoff(null)
        val next = handoff(null)
        val option = LiveSourceReturn("a", "r", 2, "old", null, "new")
        channel.beginSwitch(old, option)
        channel.beginSwitch(next, option)
        channel.finishSwitch(old, false)
        assertNull(channel.notice)
        assertSame(next, channel.pending)
        channel.finishSwitch(next, true)
        assertNull(channel.notice)
        channel.beginSwitch(old, option)
        channel.finishSwitch(old, false)
        assertSame(option, channel.notice)
        channel.finishSwitch(old, true)
        assertSame(option, channel.notice)
    }

    @Test fun switchTimingDoesNotMistakeVideoAloneForJointOutput() {
        val writes = mutableListOf<PlaybackLog>()
        val worker = Executors.newSingleThreadScheduledExecutor()
        try {
            var now = 0L
            val log = PlaybackLogRecorder(null, null, worker, { true }, { now }) { writes.add(it) }
            now = 1200L
            log.begin("Media3", "${root}b.m3u8", "HTTPS")
            now = 1400L
            log.switched(handoff(null), SceneBasis.SEGMENT, 4100L, 14100L)
            for (i in 0..3) {
                now += 500L
                log.observe(PlayerPlaybackSnapshot(isPlaying = true, isLoading = false, positionMs = now,
                    renderedFrames = i + 1, renderedAudio = if (i == 3) 10 else 0), 1)
            }
            log.close()
            worker.submit {}.get(3, TimeUnit.SECONDS)
            val change = writes.last().attempts.single().transfer!!
            assertEquals(400L, change.decisionMs)
            assertEquals(10000L, change.margin)
            assertEquals(2400L, change.jointMs)
        } finally {
            worker.shutdownNow()
        }
    }
}
