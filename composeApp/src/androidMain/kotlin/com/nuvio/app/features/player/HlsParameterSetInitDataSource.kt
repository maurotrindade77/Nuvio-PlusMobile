package com.nuvio.app.features.player

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Inspect normal segment reads for eligible VOD. Keep the bounded legacy check for ambiguous lists. */
@OptIn(UnstableApi::class)
internal class HlsParameterSetInitDataSource(
    private val upstream: DataSource,
    private val createSegmentSource: () -> DataSource,
    private val vod: VodParameterSets = VodParameterSets(),
) : DataSource {

    private var segmentHead: ByteArray? = null
    private var segmentOffset = 0
    private var playlist: ByteArray? = null
    private var playlistReadPosition = 0

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        playlist = null
        playlistReadPosition = 0
        segmentHead = null
        segmentOffset = 0
        val segment = vod.resolve(dataSpec)
        if (dataSpec.position != 0L) {
            val init = segment?.resumePrefix() ?: return upstream.open(dataSpec)
            val physical = (dataSpec.position - init.size).coerceAtLeast(0)
            val length = upstream.open(dataSpec.buildUpon().setPosition(physical).build())
            val extra = (init.size - dataSpec.position).coerceAtLeast(0).toInt()
            if (extra > 0) {
                segmentHead = init
                segmentOffset = init.size - extra
            }
            return if (length < 0) length else length + extra
        }
        val length = upstream.open(dataSpec)
        if (segment != null) {
            val bytes = segment.inspect(upstream::read) { first ->
                resultWithin(CHECK_TIMEOUT_MS) { fetchSegmentHead(first) }
            }
            segmentHead = bytes
            return if (length < 0) length else length + segment.prefixSize
        }
        if (!isPlaylist(dataSpec.uri, upstream.responseHeaders)) return length

        val body = readAll(upstream)
        val baseUri = (upstream.uri ?: dataSpec.uri).toString()
        val text = body.toString(Charsets.UTF_8)
        val rewritten = if (vod.register(baseUri, text)) null else resultWithin(CHECK_TIMEOUT_MS) {
            HlsParameterSetInit.withParameterSetInit(text, baseUri, ::fetchSegmentHead)
        }
        if (rewritten != null) Log.i(TAG, "Added an SPS/PPS init segment")
        val served = rewritten?.toByteArray(Charsets.UTF_8) ?: body
        playlist = served
        return served.size.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        segmentHead?.let { bytes ->
            val count = minOf(length, bytes.size - segmentOffset)
            if (count > 0) {
                bytes.copyInto(buffer, offset, segmentOffset, segmentOffset + count)
                segmentOffset += count
                if (segmentOffset == bytes.size) segmentHead = null
                return count
            }
            segmentHead = null
        }
        val data = playlist ?: return upstream.read(buffer, offset, length)
        val remaining = data.size - playlistReadPosition
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val count = minOf(length, remaining)
        data.copyInto(buffer, offset, playlistReadPosition, playlistReadPosition + count)
        playlistReadPosition += count
        return count
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        playlist = null
        segmentHead = null
        upstream.close()
    }

    private fun fetchSegmentHead(uri: String): ByteArray? {
        val source = createSegmentSource()
        return try {
            source.open(
                DataSpec.Builder()
                    .setUri(Uri.parse(uri))
                    .setLength(HlsParameterSetInit.SEGMENT_HEAD_BYTES.toLong())
                    .build()
            )
            // Some hosts throttle segments, so stop as soon as the start of the segment says enough.
            val head = ByteArrayOutputStream()
            val step = ByteArray(SEGMENT_HEAD_STEP_BYTES)
            while (head.size() < HlsParameterSetInit.SEGMENT_HEAD_BYTES) {
                val read = source.read(step, 0, minOf(step.size, HlsParameterSetInit.SEGMENT_HEAD_BYTES - head.size()))
                if (read == C.RESULT_END_OF_INPUT) break
                head.write(step, 0, read)
                if (HlsParameterSetInit.isSegmentHeadConclusive(head.toByteArray())) break
            }
            head.toByteArray()
        } catch (e: java.io.IOException) {
            Log.w(TAG, "Could not read segment header")
            null
        } finally {
            runCatching { source.close() }
        }
    }

    class Factory(private val upstreamFactory: DataSource.Factory) : DataSource.Factory {
        private val vod = VodParameterSets()
        override fun createDataSource(): DataSource =
            HlsParameterSetInitDataSource(upstreamFactory.createDataSource(), upstreamFactory::createDataSource, vod)
    }

    private companion object {
        const val CHECK_TIMEOUT_MS = 3_000L
        const val SEGMENT_HEAD_STEP_BYTES = 4 * 1024

        fun isPlaylist(uri: Uri, headers: Map<String, List<String>>): Boolean {
            val path = uri.path.orEmpty().lowercase()
            if (path.endsWith(".m3u8") || path.endsWith(".m3u")) return true
            return headers.entries.any { (name, values) ->
                name.equals("Content-Type", ignoreCase = true) && values.any { it.contains("mpegurl", ignoreCase = true) }
            }
        }

        fun readAll(source: DataSource): ByteArray {
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(16 * 1024)
            while (true) {
                val read = source.read(chunk, 0, chunk.size)
                if (read == C.RESULT_END_OF_INPUT) break
                out.write(chunk, 0, read)
            }
            return out.toByteArray()
        }
    }
}

private const val TAG = "HlsParameterSetInit"

/**
 * Runs [block] on its own thread and returns its result, or null when it fails or [timeoutMs]
 * passes first. A block that overruns is interrupted and left to finish in the background.
 */
internal fun <T : Any> resultWithin(timeoutMs: Long, block: () -> T?): T? {
    val task = FutureTask(Callable { block() })
    Thread(task, TAG).apply { isDaemon = true }.start()
    return try {
        task.get(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
        task.cancel(true)
        Log.w(TAG, "Checking segments took over $timeoutMs ms, playlist left as is")
        null
    } catch (e: ExecutionException) {
        Log.w(TAG, "Checking segments failed, playlist left as is", e.cause)
        null
    } catch (e: InterruptedException) {
        task.cancel(true)
        Thread.currentThread().interrupt()
        throw InterruptedIOException()
    }
}
