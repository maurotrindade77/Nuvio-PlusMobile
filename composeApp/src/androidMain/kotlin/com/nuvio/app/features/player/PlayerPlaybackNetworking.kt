package com.nuvio.app.features.player

import android.content.Context
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.nuvio.app.core.diagnostics.SentryNetworkBreadcrumbInterceptor
import com.nuvio.app.core.network.DnsHttpConnection
import com.nuvio.app.core.network.NetworkErrorInterceptor
import com.nuvio.app.core.network.withAppDns
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URL
import java.util.concurrent.TimeUnit
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

internal object PlayerPlaybackNetworking {
    internal const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private val DEFAULT_STREAM_HEADERS = mapOf(
        "User-Agent" to DEFAULT_USER_AGENT,
    )

    internal val playbackHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .withAppDns(preferIpv4 = true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .addInterceptor(NetworkErrorInterceptor())
            .addInterceptor(MediaRedirects())
            .addInterceptor(SentryNetworkBreadcrumbInterceptor(omitResource = true))
            .build()
    }

    private val loopbackPlaybackHttpClient: OkHttpClient by lazy {
        playbackHttpClient.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                val requestChain = if (isLoopbackHost(request.url.host)) {
                    chain.withReadTimeout(65, TimeUnit.SECONDS)
                } else {
                    chain
                }
                requestChain.proceed(request)
            }
            .build()
    }

    fun createHttpDataSourceFactory(
        defaultHeaders: Map<String, String> = emptyMap(),
        useLongReadTimeout: Boolean = false,
        sourceUrl: String? = null,
        eventListenerFactory: okhttp3.EventListener.Factory = okhttp3.EventListener.Factory { okhttp3.EventListener.NONE },
        httpScope: PlaybackHttpScope? = null,
        scopeInitialHeaders: Boolean = true,
        adaptive: Boolean = false,
        progressive: ProgressiveRangeCheck? = null,
    ): DataSource.Factory {
        val requestHeaders = sanitizeHeaders(defaultHeaders)
        val origin = sourceUrl?.toHttpUrlOrNull()
        val baseClient = if (useLongReadTimeout) loopbackPlaybackHttpClient else playbackHttpClient
        val client = baseClient.newBuilder()
            .eventListenerFactory(eventListenerFactory)
            .apply { measureRemoteBody(httpScope) }
            .apply {
                progressive?.let { interceptors().add(0, it) }
                if (origin != null) interceptors().add(0, MediaSourceOrigin(origin, scopeInitialHeaders, adaptive))
                applyPlaybackScope(httpScope)
            }
            .build()
        return OkHttpDataSource.Factory(client).apply {
            setDefaultRequestProperties(requestHeaders)
            if (requestHeaders.headerValue("User-Agent") == null) setUserAgent(DEFAULT_USER_AGENT)
        }
    }

    fun createDataSourceFactory(
        context: Context,
        defaultHeaders: Map<String, String> = emptyMap(),
        useLongReadTimeout: Boolean = false,
        sourceUrl: String? = null,
    ): DataSource.Factory = DefaultDataSource.Factory(
        context,
        createHttpDataSourceFactory(defaultHeaders, useLongReadTimeout, sourceUrl),
    )

    fun openConnection(
        url: String,
        headers: Map<String, String>,
        method: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        range: String? = null,
    ): HttpURLConnection = DnsHttpConnection(URL(url), playbackHttpClient).apply {
        instanceFollowRedirects = false
        connectTimeout = connectTimeoutMs
        readTimeout = readTimeoutMs
        requestMethod = method
        withDefaultUserAgent(headers).forEach(::setRequestProperty)
        range?.let { setRequestProperty("Range", it) }
    }

    internal fun probeRequest(url: HttpUrl, headers: Map<String, String>, method: String): Request =
        Request.Builder().url(url).method(method, null).apply {
            withDefaultUserAgent(headers).forEach { (name, value) -> header(name, value) }
            if (method == "GET") header("Range", "bytes=0-${ManifestPrefix.MAX_BYTES - 1}")
        }.build()

    suspend fun loadSubtitle(
        url: String,
        headers: Map<String, String>,
        sourceUrl: String? = null,
        httpScope: PlaybackHttpScope? = null,
    ): String {
        val target = url.toHttpUrlOrNull() ?: throw IOException("Invalid subtitle URL")
        val request = Request.Builder().url(target).apply {
            withDefaultUserAgent(headers).forEach { (name, value) -> header(name, value) }
        }.build()
        val client = playbackHttpClient.newBuilder().apply {
            sourceUrl?.toHttpUrlOrNull()?.let { interceptors().add(0, MediaSourceOrigin(it, scopeHeaders = false)) }
            applyPlaybackScope(httpScope)
            measureRemoteBody(httpScope)
        }.build()
        return client.newCall(request).readPlaybackResponse { response ->
            if (!response.isSuccessful) throw IOException("Subtitle HTTP ${response.code}")
            val source = response.body.source()
            val contents = Buffer()
            while (contents.size <= MAX_SUBTITLE_BYTES) {
                val read = source.read(contents, minOf(8192L, MAX_SUBTITLE_BYTES + 1 - contents.size))
                if (read < 0) break
            }
            if (contents.size > MAX_SUBTITLE_BYTES) throw IOException("Subtitle is too large")
            contents.readString(response.body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
        }
    }

    private const val MAX_SUBTITLE_BYTES = 4L * 1024 * 1024

    internal fun sessionClient(scope: PlaybackHttpScope, trace: PlaybackTraceHandle): OkHttpClient =
        playbackHttpClient.newBuilder().apply {
            applyPlaybackScope(scope)
            measureRemoteBody(scope)
            eventListenerFactory { trace.listener() }
            // Check literal addresses too. OkHttp may bypass DNS for those.
            socketFactory(SessionSocketFactory())
            connectionPool(okhttp3.ConnectionPool(2, 30, TimeUnit.SECONDS))
            addInterceptor { chain ->
                val request = chain.request()
                if (!remoteMedia(request.url.toString())) throw ProtocolException("Local destination")
                chain.proceed(request)
            }
        }.build()

    internal fun probeClient(httpScope: PlaybackHttpScope? = null): OkHttpClient = playbackHttpClient.newBuilder()
        .apply { applyPlaybackScope(httpScope) }
        .callTimeout(3, TimeUnit.SECONDS)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    internal fun addonStreamsClient(httpScope: PlaybackHttpScope): OkHttpClient = playbackHttpClient.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .apply { applyPlaybackScope(httpScope) }
        .build()

    // This runs upstream of Media3 caches and the MPV manifest rewriter.
    private fun OkHttpClient.Builder.measureRemoteBody(scope: PlaybackHttpScope?) {
        val session = scope?.usage ?: return
        addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            val peer = chain.connection()?.socket()?.inetAddress
            if (peer?.isLoopbackAddress == true || isLoopbackHost(response.request.url.host)) {
                return@addNetworkInterceptor response
            }
            val body = response.body
            val complete = session.openBody()
            // Only an opaque numeric fixture ID is permitted in an opted-in test trace.
            val requestId = response.header("X-Nuvio-Sample")?.toLongOrNull()?.toString()
            val measured = object : okhttp3.ResponseBody() {
                private val stream = object : ForwardingSource(body.source()) {
                    private var received = 0L
                    private var reported = false
                    private fun done() {
                        if (!reported) {
                            reported = true
                            complete(received, requestId)
                        }
                    }
                    override fun close() {
                        try { super.close() } finally { done() }
                    }
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        val count = super.read(sink, byteCount)
                        if (count > 0) {
                            received += count
                            session.receive(count)
                        } else if (count < 0) done()
                        return count
                    }
                }.buffer()
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun source() = stream
            }
            response.newBuilder().body(measured).build()
        }
    }

    private fun OkHttpClient.Builder.applyPlaybackScope(scope: PlaybackHttpScope?) {
        if (scope == null) return
        dispatcher(scope.dispatcher)
        interceptors().add(0, Interceptor { chain ->
            scope.ensureCurrent()
            chain.proceed(chain.request().newBuilder().tag(PlaybackHttpScope::class.java, scope).build())
        })
    }

    private fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> =
        headers.mapNotNull { (rawKey, rawValue) ->
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isBlank() || value.isBlank() || key.lowercase() in controlledHeaders ||
                runCatching { okhttp3.Headers.Builder().add(key, value) }.isFailure
            ) {
                null
            } else {
                key to value
            }
        }.toMap()

    private val controlledHeaders = transportHeaders + "range"

    private fun isLoopbackHost(host: String): Boolean = when (host.lowercase()) {
        "127.0.0.1", "localhost", "::1" -> true
        else -> false
    }

    private fun withDefaultUserAgent(headers: Map<String, String>): Map<String, String> {
        val sanitized = sanitizeHeaders(headers)
        if (sanitized.headerValue("User-Agent") != null) return sanitized
        return DEFAULT_STREAM_HEADERS + sanitized
    }

    private fun Map<String, String>.headerValue(name: String): String? =
        entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }?.value
}


internal fun HttpUrl.sameMediaOrigin(other: HttpUrl) =
    scheme == other.scheme && host == other.host && port == other.port

private val transportHeaders = setOf("host", "connection", "content-length", "transfer-encoding", "proxy-authorization")

private val publicRequestHeaders = setOf(
    "range", "accept", "accept-language", "accept-encoding", "user-agent", "icy-metadata",
)

internal fun isPublicMediaHeader(name: String): Boolean = name.lowercase() in publicRequestHeaders

/** mpv applies this list globally, including redirects and unrelated external tracks.
 * The native interface has no request-origin hook, so it must never hold private headers. */
internal fun nativeMpvHeaders(headers: Map<String, String>): Map<String, String> =
    headers.filter { (name, value) ->
        isPublicMediaHeader(name) && !name.equals("Range", ignoreCase = true) &&
            value.none { it == '\r' || it == '\n' || it == '\u0000' }
    }

private fun Request.publicHeadersOnly(): Request = newBuilder().apply {
    for (name in headers.names()) {
        if (!isPublicMediaHeader(name)) removeHeader(name)
    }
}.build()

// If the Android public suffix asset is unavailable, keep cross-origin headers stripped.
private fun HttpUrl.publicSite(): String? = try {
    topPrivateDomain()
} catch (_: IllegalStateException) {
    null
}

/** Only an explicit public site root may accompany an adaptive request to a sibling HTTPS host. */
internal fun Request.adaptiveHeaders(origin: HttpUrl): Request {
    val stripped = publicHeadersOnly()
    if (method !in setOf("GET", "HEAD") || !origin.isHttps || !url.isHttps ||
        origin.port != 443 || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return stripped
    val site = origin.publicSite() ?: return stripped
    if (url.publicSite() != site) return stripped
    return stripped.newBuilder().apply {
        for (name in listOf("Origin", "Referer")) {
            val value = this@adaptiveHeaders.headers(name).singleOrNull() ?: continue
            val root = value.toHttpUrlOrNull() ?: continue
            if (root.isHttps && root.publicSite() == site &&
                (value == "https://${root.host}" || value == "https://${root.host}/")
            ) header(name, value)
        }
    }.build()
}

// Local request metadata only. Never send this tag as an HTTP header.
internal object PlaybackMediaRoot

internal class MediaSourceOrigin(
    private val origin: HttpUrl,
    private val scopeHeaders: Boolean = true,
    private val adaptive: Boolean = false,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val downgraded = origin.isHttps && !request.url.isHttps
        if (downgraded) request.authorizeDowngrade(MediaTransportFailure.InsecureResource)
        val safe = origin.sameMediaOrigin(request.url) || (!scopeHeaders && !downgraded)
        return chain.proceed(when {
            scopeHeaders && !adaptive && request.url == origin && request.header("Range") == "bytes=0-" ->
                request.newBuilder().tag(PlaybackMediaRoot::class.java, PlaybackMediaRoot).build()
            safe -> request
            adaptive -> request.adaptiveHeaders(origin)
            else -> request.publicHeadersOnly()
        })
    }
}

internal enum class MediaTransportFailure {
    InsecureResource, InsecureRedirect, InvalidRedirect, RedirectLimit, UnsupportedMethod, Revoked,
}

internal class MediaTransportException(
    val reason: MediaTransportFailure,
    val requiresConsent: Boolean = false,
) : ProtocolException(reason.name)

private fun Request.authorizeDowngrade(reason: MediaTransportFailure) {
    val scope = tag(PlaybackHttpScope::class.java) ?: throw MediaTransportException(reason)
    scope.authorizeDowngrade(reason)
}

/** Based on the origin restrictions of NuvioTV Plus C12. Redirects are validated before connecting. */
internal class MediaRedirects : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request().let { initial ->
            val unsafe = initial.headers.names().filter { it.lowercase() in transportHeaders }
            if (unsafe.isEmpty()) initial else initial.newBuilder().apply {
                unsafe.forEach { removeHeader(it) }
            }.build()
        }
        val visited = mutableSetOf<HttpUrl>()
        repeat(MAX_REDIRECTS + 1) { hop ->
            val key = request.url.newBuilder().fragment(null).build()
            if (!visited.add(key)) throw MediaTransportException(MediaTransportFailure.RedirectLimit)
            request.tag(PlaybackHttpScope::class.java)?.ensureCurrent()
            var response = chain.proceed(request)
            // An open-ended read from zero needs no seek. Some media endpoints reject
            // that range but serve the same representation as a full GET. Keep the
            // current stripped request and redirect budget. Removing Range bounds this to once.
            if (response.rejectedOpeningRange() && response.header("Retry-After") == null &&
                response.header("WWW-Authenticate") == null && response.header("Proxy-Authenticate") == null &&
                request.tag(PlaybackMediaRoot::class.java) != null && chain.request().method == "GET" &&
                request.headers("Range").singleOrNull() == "bytes=0-" &&
                chain.request().headers.names().none { it.startsWith("If-", ignoreCase = true) }
            ) {
                response.close()
                request.tag(PlaybackHttpScope::class.java)?.ensureCurrent()
                request = request.newBuilder().removeHeader("Range").build()
                response = chain.proceed(request)
            }
            if (response.code !in redirectCodes || request.tag(MpvResumeRequest::class.java) != null) return response
            val location = response.header("Location") ?: return response
            response.close()
            val target = request.url.resolve(location)
                ?: throw MediaTransportException(MediaTransportFailure.InvalidRedirect)
            if (target.encodedUsername.isNotEmpty() || target.encodedPassword.isNotEmpty()) {
                throw MediaTransportException(MediaTransportFailure.InvalidRedirect)
            }
            if (request.url.isHttps && !target.isHttps) request.authorizeDowngrade(MediaTransportFailure.InsecureRedirect)
            if (hop == MAX_REDIRECTS) throw MediaTransportException(MediaTransportFailure.RedirectLimit)
            // Scraper form submissions may point to a GET. Never replay a body at a redirect.
            if (request.method == "POST" && response.code in 301..303) {
                request = request.newBuilder().get().removeHeader("Content-Type")
                    .removeHeader("Content-Encoding").build()
            } else if (request.method != "GET" && request.method != "HEAD") {
                throw MediaTransportException(MediaTransportFailure.UnsupportedMethod)
            }
            val scoped = if (request.url.sameMediaOrigin(target)) request else request.publicHeadersOnly()
            request = scoped.newBuilder().url(target).build()
        }
        error("Unreachable redirect state")
    }

    private fun Response.rejectedOpeningRange(): Boolean {
        if (code != 416) return code == 406
        // A range from byte zero is satisfiable for any non-empty file. Some
        // origins reject the range syntax, but can serve an ordinary GET.
        // Do not replay empty resources or contradictory size declarations.
        val declarations = headers("Content-Range")
        if (declarations.isEmpty()) return true
        val value = declarations.singleOrNull() ?: return false
        val total = unsatisfiedRange.matchEntire(value)?.groupValues?.get(1)?.toLongOrNull()
        return total != null && total > 0L
    }

    private companion object {
        const val MAX_REDIRECTS = 8
        val unsatisfiedRange = Regex("""bytes[ \t]+[*]/([0-9]{1,19})""", RegexOption.IGNORE_CASE)
        val redirectCodes = setOf(301, 302, 303, 307, 308)
    }
}

/** Reject loopback both for redirects and when the chosen resolver returns a local address. */
private class SessionSocketFactory : javax.net.SocketFactory() {
    override fun createSocket() = object : java.net.Socket() {
        override fun connect(endpoint: java.net.SocketAddress, timeout: Int) {
            val address = (endpoint as? java.net.InetSocketAddress)?.address
            if (address == null || address.isLoopbackAddress || address.isAnyLocalAddress)
                throw ProtocolException("Invalid media route")
            super.connect(endpoint, timeout)
        }
    }
    override fun createSocket(host: String, port: Int): java.net.Socket = throw ProtocolException()
    override fun createSocket(host: String, port: Int, local: java.net.InetAddress, bind: Int): java.net.Socket = throw ProtocolException()
    override fun createSocket(host: java.net.InetAddress, port: Int): java.net.Socket = throw ProtocolException()
    override fun createSocket(host: java.net.InetAddress, port: Int, local: java.net.InetAddress, bind: Int): java.net.Socket = throw ProtocolException()
}
