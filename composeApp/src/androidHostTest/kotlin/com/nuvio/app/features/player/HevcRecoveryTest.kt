package com.nuvio.app.features.player

import android.app.Application
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import kotlin.test.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HevcRecoveryTest {
    private val mime = MimeTypes.VIDEO_H265
    private val main10 = Format.Builder().setSampleMimeType(mime).setCodecs("hvc1.2.4.H150.90").build()
    private val codec = "c2.android.hevc.decoder"
    private val failure = PlaybackException.ERROR_CODE_DECODING_FAILED
    private val limit = C.FORMAT_EXCEEDS_CAPABILITIES

    // Real Media3 capability checks, only the Android profile list is synthetic.
    private fun decoder(
        name: String = codec, profileId: Int = CodecProfileLevel.HEVCProfileMain10,
        maximum: Int = CodecProfileLevel.HEVCHighTierLevel5, hw: Boolean = false,
    ): MediaCodecInfo {
        val caps = CodecCapabilities().apply {
            profileLevels = arrayOf(CodecProfileLevel().apply { profile = profileId; level = maximum })
            colorFormats = intArrayOf(CodecCapabilities.COLOR_FormatSurface)
        }
        return MediaCodecInfo.newInstance(name, mime, mime, caps, hw, !hw, false, true, false)
    }

    private fun observe(vararg codecs: MediaCodecInfo) =
        HevcRecovery(MediaCodecSelector { _, _, _ -> codecs.toList() }).apply {
            getDecoderInfos(mime, false, false)
            initialized = codec
        }

    @Test fun codecChangeInvalidatesSupportForTheSameFormat() {
        val available = mutableListOf(decoder(profileId = CodecProfileLevel.HEVCProfileMain))
        val probe = HevcRecovery(MediaCodecSelector { _, _, _ -> available })
        probe.getDecoderInfos(mime, false, false)
        probe.initialized = codec
        assertEquals(0, probe.playing(main10)?.compatible)
        assertEquals(0, probe.inspect(main10, failure, limit)?.report?.compatible)
        available[0] = decoder()
        probe.getDecoderInfos(mime, false, false)
        assertEquals(1, probe.inspect(main10, failure, limit)?.report?.compatible)
        assertNull(probe.inspect(main10, failure, limit, tunneled = true)?.report?.compatible)
    }

    @Test fun mainOnlyDoesNotSupportEitherMain10Tier() {
        val probe = observe(decoder(profileId = CodecProfileLevel.HEVCProfileMain))
        for (tier in listOf("L","H")) {
            val input = main10.buildUpon().setCodecs("hvc1.2.4.${tier}150.90").build()
            val report = assertNotNull(probe.playing(input))
            assertEquals(2, report.profile)
            assertEquals(150, report.level)
            assertEquals(tier, report.tier)
            assertEquals(1, report.available)
            assertEquals(0, report.compatible)
            assertEquals(HevcAction.PLAYING, report.action)
            val error = PlaybackException("private", null, failure)
            assertEquals(HevcAction.EXHAUSTED, probe.failure(input, error, limit, false)?.report?.action)
        }
        val eight = main10.buildUpon().setCodecs("hvc1.1.6.H150.90").build()
        assertEquals(1, probe.playing(eight)?.compatible)
    }

    @Test fun sameProfileCanHaveAnInsufficientLevel() {
        val probe = observe(decoder(maximum = CodecProfileLevel.HEVCMainTierLevel4))
        assertEquals(0, probe.playing(main10)?.compatible)
        assertEquals(1, probe.playing(main10.buildUpon().setCodecs("hev1.2.4.L120.90").build())?.compatible)
        assertEquals(HevcAction.EXHAUSTED, probe.inspect(main10, failure, limit)?.report?.action)
    }

    @Test fun differentWorkingHardwareGetsOneRetryWithoutChangingAudioOrSecureSelection() {
        val next = "c2.vendor.hevc.decoder"
        val candidates = listOf(decoder(), decoder(next, hw = true))
        val delegate = MediaCodecSelector { _, _, _ -> candidates }
        val first = HevcRecovery(delegate)
        assertSame(candidates, first.getDecoderInfos(mime,false,false))
        first.initialized = codec
        assertEquals(HevcAction.PLAYING, first.playing(main10)?.action)
        val plan = assertNotNull(first.inspect(main10, failure, C.FORMAT_HANDLED))
        assertEquals(next, plan.alternate)
        assertEquals(HevcAction.PLATFORM, plan.report.action)
        val second = HevcRecovery(delegate, plan.alternate)
        assertSame(candidates, second.getDecoderInfos(MimeTypes.AUDIO_AAC,false,false))
        assertSame(candidates, second.getDecoderInfos(mime,true,false))
        assertSame(candidates, second.getDecoderInfos(mime,false,true))
        assertEquals(next, second.getDecoderInfos(mime,false,false).first().name)
        second.initialized = next
        assertEquals(HevcAction.EXHAUSTED, second.inspect(main10, failure, C.FORMAT_HANDLED)?.report?.action)
    }

    @Test fun noOtherCodecForTheCurrentDecoderSkipsExtensionRetry() {
        val probe = observe(decoder(hw = true))
        assertEquals(true, probe.playing(main10)?.hardware)
        assertEquals(HevcAction.EXHAUSTED, probe.inspect(main10, failure, C.FORMAT_HANDLED)?.report?.action)
        assertEquals(HevcAction.STANDARD, probe.inspect(main10, failure, limit, transient = true)?.report?.action)
    }

    @Test fun protectedHdrTunneledAndUnknownFormatsKeepTheExistingPath() {
        val probe = observe(decoder())
        val hdr = ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_ST2084).build()
        for (input in listOf(
            main10.buildUpon().setColorInfo(hdr).build(),
            main10.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build(),
            main10.buildUpon().setCodecs("dvhe.07.06").build(),
            main10.buildUpon().setCodecs(null).build(),
        )) assertEquals(HevcAction.STANDARD, probe.inspect(input, failure, limit)?.report?.action)
        assertEquals(HevcAction.STANDARD, probe.inspect(main10, failure, limit, tunneled = true)?.report?.action)
        assertEquals(HevcAction.STANDARD, probe.inspect(main10, 4006, limit)?.report?.action)
        assertNull(probe.inspect(main10.buildUpon().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).build(),failure,limit))
        assertNull(probe.inspect(main10.buildUpon().setSampleMimeType(MimeTypes.AUDIO_AAC).build(),failure,limit))
    }

    @Test fun neverWriteFreeFormDeviceOrSourceStrings() {
        val probe = observe(decoder())
        for (unsafe in listOf("https://host/private", "OMX.private.token?key=1", "c2."+ "a".repeat(100)+".hevc")) {
            probe.initialized = unsafe
            assertNull(probe.playing(main10)?.component)
        }
        probe.initialized = codec
        assertEquals(codec,probe.playing(main10)?.component)
    }
}
