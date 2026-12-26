@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import com.nuvio.app.core.network.AppDns
import com.nuvio.app.features.addons.AddonDeferred
import com.nuvio.app.features.streams.StreamItem
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlin.test.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LivePlaylistRecoveryTest {
    private val entry = "https://fixtures.invalid/master.m3u8"
    private val child = "https://fixtures.invalid/child.m3u8"
    private val player = mockk<ExoPlayer>(relaxed = true)
    private val same = StreamItem(name = "A", addonName = "Test", addonId = "addon:x", url = "https://fixtures.invalid/a")
    private val other = same.copy(name = "B", url = "https://fixtures.invalid/b")
    private val applied = mutableListOf<StreamItem>()
    private val http = InvalidResponseCodeException(404, null, null, emptyMap(), DataSpec(Uri.parse(child)), ByteArray(0))
    private val policy = MediaRetryAfter({ 100L }, { 0L })
    // A previous test can leave Robolectric's process-wide network unvalidated.
    private val available = MutableStateFlow(true)
    private val generation = MutableStateFlow(1L)

    @BeforeTest fun installNetwork() {
        mockkObject(AppDns)
        every { AppDns.internetValidated } returns available
        every { AppDns.networkChanges } returns generation
    }

    @AfterTest fun restoreNetwork() = unmockkObject(AppDns)

    private var queries = 0
    private var current = true
    private var ahead = 38_207L
    private var failed = false
    private val terminal = mockk<ExoPlaybackException>()
    private fun list(seq: Int): HlsMediaPlaylist {
        val text = """
            #EXTM3U
            #EXT-X-TARGETDURATION:15
            #EXT-X-MEDIA-SEQUENCE:$seq
            #EXTINF:15,
            $seq.ts
            #EXTINF:15,
            ${seq + 1}.ts
            #EXTINF:15,
            ${seq + 2}.ts
        """.trimIndent()
        return HlsPlaylistParser().parse(Uri.parse(child), text.byteInputStream()) as HlsMediaPlaylist
    }

    private fun controller(response: suspend () -> LiveChoices? = { LiveChoices(same, other) }): LivePlaylistRecovery {
        val manifest = HlsManifest::class.java.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(HlsMultivariantPlaylist.EMPTY, list(1319)) as HlsManifest
        every { player.currentManifest } returns manifest
        every { player.isCurrentMediaItemLive } returns true
        every { player.isCurrentMediaItemDynamic } returns true
        every { player.isPlaying } answers { !failed }
        every { player.playWhenReady } returns true
        every { player.totalBufferedDuration } answers { ahead }
        every { player.playerError } answers { if (failed) terminal else null }
        val actions = LiveManifestActions(LiveManifestSession(), { current }, { started ->
            started()
            queries++
            response()
        }, { item -> applied.add(item) }, { fail("Unexpected failure") })
        return LivePlaylistRecovery(player, actions, LivePlaybackTrace.Handle(null), policy) {
            current && policy.remainingMs() == 0L
        }
    }

    @Test fun waitsForFailureThenUsesOnlyOneResponseAcrossTwoRejections() = runTest {
        val control = controller()
        repeat(3) { control.schedule(this, http, child, ahead) }
        advanceTimeBy(29_207)
        assertEquals(0, queries)
        runCurrent()
        assertEquals(1, queries)
        assertTrue(applied.isEmpty())
        verify(exactly = 0) { player.prepare() }
        failed = true
        assertTrue(control.recover(http, LiveResource.Manifest, entry))
        assertEquals(listOf(same), applied)
        assertTrue(control.recover(http, LiveResource.Manifest, entry))
        assertEquals(listOf(same, other), applied)
        assertFalse(control.recover(http, LiveResource.Manifest, entry))
        assertEquals(1, queries)
    }

    @Test fun joinsAnOngoingLookupAndDoesNotRetry() = runTest {
        val control = controller { delay(4000L); LiveChoices(same, null) }
        control.schedule(this, http, child, 5_000)
        advanceTimeBy(3_000)
        failed = true
        assertTrue(control.recover(http, LiveResource.Manifest, entry))
        assertEquals(1, queries)
        assertEquals(listOf(same), applied)
    }

    @Test fun ignoresLateOrObsoleteReplies() = runTest {
        val control = controller()
        control.schedule(this, http, child, 5_000)
        advanceTimeBy(2_100)
        control.timelineChanged(list(1320))
        failed = true
        assertFalse(control.recover(http, LiveResource.Manifest, entry))
        failed = false
        control.schedule(this, http, child, 5_000)
        advanceTimeBy(17_001)
        failed = true
        assertFalse(control.recover(http, LiveResource.Manifest, entry))
        assertTrue(applied.isEmpty())
    }

    @Test fun aServerDeadlineOnTheLookupAlsoBlocksReopening() = runTest {
        val control = controller { throw AddonDeferred(429, 30_000) }
        control.schedule(this, http, child, 5_000)
        advanceTimeBy(3_000)
        assertEquals(30_000L, policy.remainingMs())
        failed = true
        assertFalse(control.recover(http, LiveResource.Manifest, entry))
        assertTrue(applied.isEmpty())
    }

    @Test fun noRequestWithoutValidatedNetworkAndNoSwitchAfterNetworkChange() = runTest {
        val control = controller()
        available.value = false
        control.schedule(this, http, child, 5_000)
        advanceTimeBy(3_000)
        assertEquals(0, queries)
        available.value = true
        control.schedule(this, http, child, 5_000)
        advanceTimeBy(3_000)
        assertEquals(1, queries)
        generation.value++
        failed = true
        assertFalse(control.recover(http, LiveResource.Manifest, entry))
        assertTrue(applied.isEmpty())
    }

    @Test fun noProbesOnPauseRefreshExitOrManualDelay() = runTest {
        val control = controller()
        control.schedule(this, http, child, 4_999)
        advanceTimeBy(6_000)
        control.schedule(this, http, child, 5_000)
        control.playlistLoaded(child, child)
        advanceTimeBy(3_000)
        control.schedule(this, http, child, 5_000)
        control.timelineChanged(list(1320))
        advanceTimeBy(3_000)
        control.schedule(this, http, child, 5_000)
        current = false
        advanceTimeBy(3_000)
        current = true
        control.schedule(this, http, child, 5_000)
        ahead = 999L
        advanceTimeBy(3_000)
        ahead = 5_000L
        control.schedule(this, http, child, ahead)
        control.interrupt(manualDelay = true)
        control.schedule(this, http, child, ahead)
        advanceTimeBy(6_000)
        assertEquals(0, queries)
        assertTrue(applied.isEmpty())
    }
}
