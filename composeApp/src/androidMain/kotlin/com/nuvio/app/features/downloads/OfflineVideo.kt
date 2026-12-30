package com.nuvio.app.features.downloads

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

internal open class InvalidOfflineVideo : IOException("Invalid or unsupported video")
// Reject the response without deleting any previously verified bytes.
internal class InvalidDownloadRange(val reason: Reason = Reason.Range) : InvalidOfflineVideo() {
    enum class Reason { Range, Changed, Playlist, NonVideo, Empty, Encoding }
}
internal class InsufficientStorage : IOException("Insufficient storage")

// Reading a local sample also handles extensionless URLs and MP4 indexes at EOF.
// Never prepare a player, make another HTTP request, or allocate a full video buffer.
@OptIn(UnstableApi::class)
internal fun hasOfflineVideo(file: File): Boolean = try {
    RandomAccessFile(file, "r").use { source ->
        val length = source.length()
        var budget = 32L * 1024 * 1024
        val reader = DataReader { bytes, start, count ->
            if (budget <= 0L) throw InvalidOfflineVideo()
            source.read(bytes, start, minOf(count.toLong(), budget).toInt()).also {
                if (it > 0) budget -= it
            }
        }
        fun inputAt(position: Long): DefaultExtractorInput {
            if (position !in 0L until length) throw InvalidOfflineVideo()
            source.seek(position)
            return DefaultExtractorInput(reader, position, length)
        }
        val extractor = DefaultExtractorsFactory().createExtractors().firstOrNull {
            it.sniff(inputAt(0L))
        } ?: return false
        try {
            var sample = false
            extractor.init(object : ExtractorOutput {
                override fun seekMap(seekMap: SeekMap) = Unit
                override fun endTracks() = Unit
                override fun track(id: Int, type: Int): TrackOutput {
                    if (type != C.TRACK_TYPE_VIDEO) return DiscardingTrackOutput()
                    return object : ForwardingTrackOutput(DiscardingTrackOutput()) {
                        private var video = false
                        override fun format(format: Format) {
                            video = MimeTypes.isVideo(format.sampleMimeType) && format.drmInitData == null
                        }
                        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                            if (video && size > 0 && cryptoData == null) sample = true
                        }
                    }
                }
            })
            val seek = PositionHolder()
            var input = inputAt(0)
            repeat(2048) {
                when (extractor.read(input, seek)) {
                    Extractor.RESULT_SEEK -> input = inputAt(seek.position)
                    Extractor.RESULT_END_OF_INPUT -> return sample
                }
                if (sample) return true
            }
            false
        } finally {
            extractor.release()
        }
    }
} catch (_: IOException) {
    false
} catch (_: RuntimeException) {
    false
}
