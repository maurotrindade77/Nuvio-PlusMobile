package com.nuvio.app.features.player

import androidx.media3.common.MimeTypes
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Bounded manifest inspection inspired by NuvioTV Plus and BestCine. */
internal object ManifestPrefix {
    const val MAX_BYTES = 8 * 1024

    private val dashPreamble = Regex("""\A\s*(?:(?:<!--.*?-->|<\?[a-zA-Z_:][\w.:-]*(?:\s[^?]*)?\?>)\s*)*""", RegexOption.DOT_MATCHES_ALL)
    private val internalDoctype = Regex("""\A<!DOCTYPE\s+MPD\s*(?:\[([^\]]*)\]\s*)?>\s*""")
    private val unsafeDeclarations = Regex("""<!ENTITY|\bSYSTEM\b|\bPUBLIC\b|%""")
    private val dashRoot = Regex("""\A<MPD(?=[\s>/])(?:[^<>"']++|"[^"]*"|'[^']*')*>""")
    private val hlsTag = Regex("""(?m)^#EXT-X-(?:STREAM-INF:|I-FRAME-STREAM-INF:|MEDIA:|TARGETDURATION:|PART-INF:|MEDIA-SEQUENCE:)""")

    fun read(input: InputStream): String? {
        val prefix = ByteArray(MAX_BYTES)
        var read = 0
        while (read < prefix.size) {
            val count = input.read(prefix, read, minOf(1024, prefix.size - read))
            if (count <= 0) break
            read += count
            // Sniff binary containers too, including fragmented EBML, ftyp and TS headers.
            if ((0 until read).any { prefix[it] == 0.toByte() } ||
                prefix[0] == 0x1a.toByte() || prefix[0] == 0x47.toByte()
            ) {
                mimeTypeFromHeader(prefix.copyOf(read))?.let { return it }
                if (read >= 189) return null
                continue
            }
            val text = prefix.decodeToString(endIndex = read).removePrefix("\uFEFF")
            if (isDash(text)) return MimeTypes.APPLICATION_MPD
            if (text.lineSequence().firstOrNull()?.trimEnd() == "#EXTM3U" && hlsTag.containsMatchIn(text)) {
                return MimeTypes.APPLICATION_M3U8
            }
        }
        return mimeTypeFromHeader(prefix.copyOf(read))
    }

    private fun isDash(text: String): Boolean {
        var tail = text.drop(dashPreamble.find(text)?.value.orEmpty().length)
        if (tail.startsWith("<!DOCTYPE")) {
            val declaration = internalDoctype.find(tail) ?: return false
            if (unsafeDeclarations.containsMatchIn(declaration.groupValues[1])) return false
            tail = tail.drop(declaration.value.length)
            tail = tail.drop(dashPreamble.find(tail)?.value.orEmpty().length)
        }
        return dashRoot.containsMatchIn(tail)
    }
}

internal suspend fun probeMimeType(
    url: String,
    headers: Map<String, String>,
    httpScope: PlaybackHttpScope? = null,
): String? {
    val target = url.toHttpUrlOrNull() ?: return null
    val client = PlayerPlaybackNetworking.probeClient(httpScope)
    // A HEAD is advisory and may be stale. Inspect the bounded GET first so
    // a conclusive response only resolves the source and its redirects once.
    val get = client.newCall(PlayerPlaybackNetworking.probeRequest(target, headers, "GET"))
    val result = try {
        get.readPlaybackResponse { response ->
            val canAskForHeaders = (response.isSuccessful || response.code in setOf(405, 406, 416, 501)) &&
                response.header("Retry-After") == null && response.header("WWW-Authenticate") == null &&
                response.header("Proxy-Authenticate") == null
            val mime = if (response.isSuccessful) {
                val detected = try {
                    ManifestPrefix.read(response.body.byteStream())
                } catch (error: IOException) {
                    if (error.hasPlaybackTlsFailure() || error is MediaTransportException) throw error
                    return@readPlaybackResponse ProbeResult(null, canAskForHeaders)
                }
                detected ?: normalizeMimeType(response.header("Content-Type"))
                    ?: inferMimeTypeFromPath(response.request.url.encodedPath)
            } else null
            ProbeResult(mime, canAskForHeaders)
        }
    } catch (error: IOException) {
        if (error.hasPlaybackTlsFailure() || error is MediaTransportException) throw error
        // Keep the metadata-only fallback for sources that interrupt range reads.
        ProbeResult(null, true)
    }
    if (result.mime != null || !result.allowHead) return result.mime
    httpScope?.ensureCurrent()
    return try {
        client.newCall(PlayerPlaybackNetworking.probeRequest(target, headers, "HEAD")).readPlaybackResponse {
            if (it.isSuccessful) normalizeMimeType(it.header("Content-Type")) else null
        }
    } catch (error: IOException) {
        if (error.hasPlaybackTlsFailure() || error is MediaTransportException) throw error
        null
    }
}

private data class ProbeResult(val mime: String?, val allowHead: Boolean)

internal suspend fun <T> Call.readPlaybackResponse(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use {
                        if (!continuation.isActive) return
                        read(it)
                    }
                } catch (error: Exception) {
                    continuation.resumeWithException(error)
                    return
                }
                continuation.resume(result)
            }
        })
    }
