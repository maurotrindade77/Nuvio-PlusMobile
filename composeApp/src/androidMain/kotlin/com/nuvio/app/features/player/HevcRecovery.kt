package com.nuvio.app.features.player

import android.media.MediaCodec
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import kotlinx.serialization.Serializable

/** Only the private playback fixture installs a non-default selector. */
internal val LocalVideoCodecs = staticCompositionLocalOf { MediaCodecSelector.DEFAULT }

@Serializable
internal enum class HevcAction { PLAYING, PLATFORM, EXHAUSTED, STANDARD }

@Serializable
internal data class HevcReport(
    val profile: Int?, val level: Int?, val tier: String?, val component: String?,
    val width: Int?, val height: Int?, val fps: Int?, val hardware: Boolean?,
    val available: Int?, val compatible: Int?, val error: Int?, val support: Int?,
    val platformError: Int?, val action: HevcAction,
)

internal data class HevcPlan(val report: HevcReport, val alternate: String? = null)

private val componentPattern = Regex("""(?:c2|OMX)[.][a-zA-Z0-9_-]+(?:[.][a-zA-Z0-9_-]+){1,8}""")
private val hevcId = Regex("""(?:hev1|hvc1)[.][ABC]?(\d{1,2})[.][a-fA-F0-9]+[.]([LH])(\d{1,3})(?:[.][a-fA-F0-9]{1,2}){0,6}""")

// Query the list Media3 actually used for this player. No extra prepare, network probe or
// package-wide device cache. A failed capability query must not be interpreted as zero support.
internal class HevcRecovery(
    private val delegate: MediaCodecSelector,
    private val preferred: String? = null,
) : MediaCodecSelector {
    @Volatile private var clear: List<MediaCodecInfo>? = null
    var initialized: String? = null
    private var input: Format? = null

    // A decoder error can follow the format/initialization callbacks immediately.
    // Reuse only the last successful check for these exact objects on this player.
    private class Support(
        val format: Format,
        val decoders: List<MediaCodecInfo>,
        val compatible: List<MediaCodecInfo>,
    )
    private var lastSupport: Support? = null

    private fun compatible(format: Format, decoders: List<MediaCodecInfo>): List<MediaCodecInfo>? {
        val previous = lastSupport
        if (previous != null && previous.format === format && previous.decoders === decoders) return previous.compatible
        val matches = runCatching { decoders.filter { it.isFormatSupported(format) } }.getOrNull() ?: return null
        lastSupport = Support(format, decoders, matches)
        return matches
    }


    override fun getDecoderInfos(mimeType: String, requiresSecureDecoder: Boolean,
                                 requiresTunnelingDecoder: Boolean): List<MediaCodecInfo> {
        val codecs = delegate.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        if (mimeType != MimeTypes.VIDEO_H265 || requiresSecureDecoder || requiresTunnelingDecoder) return codecs
        clear = codecs.toList()
        // Preserve the platform's normal ordering until a confirmed decode failure.
        return if (preferred == null) codecs else codecs.sortedByDescending { it.name == preferred }
    }

    fun playing(format: Format?): HevcReport? {
        if (format != null) input = format
        val current = input ?: return null
        if (initialized == null) return null
        return inspect(current)?.report
    }

    fun failure(format: Format, error: PlaybackException, support: Int, tunneled: Boolean): HevcPlan? {
        val causes = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
        val platform = causes.filterIsInstance<MediaCodec.CodecException>().firstOrNull()
        val failed = causes.filterIsInstance<MediaCodecDecoderException>().firstOrNull()?.codecInfo?.name
            ?: causes.filterIsInstance<MediaCodecRenderer.DecoderInitializationException>().firstOrNull()?.codecInfo?.name
        return inspect(format, error.errorCode, support, platform?.errorCode, tunneled, platform?.isTransient == true, failed)
    }

    internal fun inspect(
        format: Format, code: Int? = null, support: Int? = null, platformError: Int? = null,
        tunneled: Boolean = false, transient: Boolean = false, failed: String? = null,
    ): HevcPlan? {
        if (format.sampleMimeType != MimeTypes.VIDEO_H265) return null
        val codec = format.codecs.orEmpty()
        val parts = hevcId.matchEntire(codec)?.groupValues
        val current = failed ?: initialized
        val encrypted = format.drmInitData != null || format.cryptoType != C.CRYPTO_TYPE_NONE
        val list = clear?.takeUnless { tunneled || encrypted }
        val matches = list?.let { compatible(format, it) }
        val eligible = !transient && !encrypted && !tunneled && !ColorInfo.isTransferHdr(format.colorInfo) &&
            parts != null && code in setOf(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
        val next = if (eligible && preferred == null && current != null &&
            support == C.FORMAT_HANDLED && list?.any { it.name == current } == true
        ) matches?.firstOrNull { it.name != current && it.hardwareAccelerated }?.name else null
        val action = when {
            code == null -> HevcAction.PLAYING
            !eligible -> HevcAction.STANDARD
            next != null -> HevcAction.PLATFORM
            // No FFmpeg HEVC video renderer ships in Full. PREFER only changes audio and AV1.
            preferred != null || support == C.FORMAT_EXCEEDS_CAPABILITIES ||
                support == C.FORMAT_UNSUPPORTED_SUBTYPE || matches?.isEmpty() == true ||
                (current != null && matches?.all { it.name == current } == true) -> HevcAction.EXHAUSTED
            else -> HevcAction.STANDARD
        }
        return HevcPlan(HevcReport(
            parts?.get(1)?.toIntOrNull(), parts?.get(3)?.toIntOrNull(), parts?.get(2),
            current?.takeIf { it.length <= 96 && componentPattern.matches(it) },
            format.width.takeIf { it > 0 }, format.height.takeIf { it > 0 },
            format.frameRate.takeIf { it in 1f..1000f }?.toInt(),
            list?.firstOrNull { it.name == current }?.hardwareAccelerated,
            list?.size, matches?.size, code, support, platformError, action,
        ), next)
    }
}
