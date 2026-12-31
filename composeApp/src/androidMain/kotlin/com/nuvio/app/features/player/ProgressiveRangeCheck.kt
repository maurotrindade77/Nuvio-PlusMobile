package com.nuvio.app.features.player

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.net.ProtocolException
import java.security.MessageDigest

internal enum class IntervalIssue { RANGE, SIZE, ETAG }
internal class MediaIntervalFailure(val reason: IntervalIssue) : ProtocolException("Media interval: $reason")

/** One progressive resource per factory. No probes and no transfer of validators between visits. */
internal class ProgressiveRangeCheck(private val entry: HttpUrl) : Interceptor {
    private var validator: ByteArray? = null
    private var size: Long? = null
    private val file = entry.pathSegments.last().substringAfterLast('.', "").lowercase() in VIDEO

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (request.method != "GET" || request.url != entry || (response.code != 200 && response.code != 206)) return response
        val type = response.header("Content-Type").orEmpty().substringBefore(";").trim().lowercase()
        if ("mpegurl" in type || type == "application/dash+xml" || type == "video/mp2t") return response
        val progressive = type.startsWith("video/") || type.startsWith("audio/") || file
        if (!progressive) return response
        // MediaRedirects can retry an opening bytes=0- as a plain GET. An
        // unsolicited 206 on the retry must cover the whole representation.
        val range = response.request.header("Range")
        val issue = when {
            response.code == 206 && response.headers("Content-Range").size != 1 -> IntervalIssue.RANGE
            response.code == 206 && range == null && (
                response.headers("Content-Length").size != 1 || response.header("Transfer-Encoding") != null ||
                    response.headers("Content-Encoding").any { !it.equals("identity", true) }
                ) -> IntervalIssue.RANGE
            else -> validate(range, response.code, response.header("Content-Range"),
                response.body.contentLength(), response.header("ETag"))
        }
        if (issue != null) {
            response.close()
            throw MediaIntervalFailure(issue)
        }
        return response
    }

    internal fun accepts(request: String?, code: Int, served: String?, length: Long, tag: String?) =
        validate(request,code,served,length,tag) == null

    @Synchronized
    private fun validate(request: String?, code: Int, served: String?, length: Long, tag: String?): IntervalIssue? {
        val total = if (code == 206) {
            val interval = CONTENT.matchEntire(served.orEmpty())?.groupValues ?: return IntervalIssue.RANGE
            val first = interval[1].toLongOrNull() ?: return IntervalIssue.RANGE
            val last = interval[2].toLongOrNull() ?: return IntervalIssue.RANGE
            if (last < first || last == Long.MAX_VALUE) return IntervalIssue.RANGE
            if (length >= 0 && length != last - first + 1) return IntervalIssue.RANGE
            val advertisedSize = if (interval[3] == "*") null
                else interval[3].toLongOrNull()?.takeIf { it > last } ?: return IntervalIssue.RANGE
            if (request == null) {
                // Some origins label the entire file as 206 even for a plain GET.
                // Only accept a provably complete interval, never a prefix as EOF.
                if (first != 0L || length != advertisedSize || last + 1 != advertisedSize) return IntervalIssue.RANGE
            } else {
                val asked = RANGE.matchEntire(request)?.groupValues ?: return IntervalIssue.RANGE
                if (first != asked[1].toLongOrNull()) return IntervalIssue.RANGE
                if (asked[2].isNotEmpty() && last > (asked[2].toLongOrNull() ?: return IntervalIssue.RANGE)) return IntervalIssue.RANGE
            }
            advertisedSize
        } else length.takeIf { it >= 0 }
        // A 200 response is read as an entire representation. Media3 performs the offset skip.
        if (total != null && size != null && total != size) return IntervalIssue.SIZE
        val strong = tag?.takeIf { it.length in 2..512 && it.first() == '"' && it.last() == '"' }
            ?.let { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()) }
        if (strong != null && validator != null && !strong.contentEquals(validator)) return IntervalIssue.ETAG
        if (strong != null) validator = strong
        if (total != null) size = total
        return null
    }

    private var resumed = false

    @Synchronized
    internal fun restartAfterChange(issue: IntervalIssue): Boolean {
        if (issue != IntervalIssue.ETAG || resumed) return false
        resumed = true
        validator = null
        size = null
        return true
    }

    companion object {
        fun forSource(url: String): ProgressiveRangeCheck? {
            val entry = url.toHttpUrlOrNull() ?: return null
            if (entry.encodedPath.endsWith(".m3u8",true) || entry.encodedPath.endsWith(".mpd",true)) return null
            return ProgressiveRangeCheck(entry)
        }

        private val VIDEO = setOf("mp4","m4v","mkv","webm","avi","mov","mpg","mpeg")
        private val RANGE = Regex("bytes=([0-9]{1,19})-([0-9]{0,19})",RegexOption.IGNORE_CASE)
        private val CONTENT = Regex("bytes +([0-9]{1,19})-([0-9]{1,19})/([0-9]{1,19}|[*])",RegexOption.IGNORE_CASE)
    }
}
