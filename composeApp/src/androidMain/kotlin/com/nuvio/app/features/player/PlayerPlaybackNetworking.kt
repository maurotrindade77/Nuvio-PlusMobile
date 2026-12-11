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
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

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
            .addInterceptor(MediaRedirects(MediaHttpCompatibility::isAllowed))
            .addInterceptor(SentryNetworkBreadcrumbInterceptor())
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
    ): DataSource.Factory {
        val requestHeaders = sanitizeHeaders(defaultHeaders)
        val origin = sourceUrl?.toHttpUrlOrNull()
        val baseClient = if (useLongReadTimeout) loopbackPlaybackHttpClient else playbackHttpClient
        val client = baseClient.newBuilder()
            .eventListenerFactory(eventListenerFactory)
            .apply {
                if (origin != null) {
                    interceptors().add(0, MediaSourceOrigin(origin, MediaHttpCompatibility::isAllowed))
                }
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

    suspend fun loadSubtitle(url: String, headers: Map<String, String>): String {
        val target = url.toHttpUrlOrNull() ?: throw IOException("Invalid subtitle URL")
        val request = Request.Builder().url(target).apply {
            withDefaultUserAgent(headers).forEach { (name, value) -> header(name, value) }
        }.build()
        return playbackHttpClient.newCall(request).readPlaybackResponse { response ->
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

    internal fun probeClient(): OkHttpClient = playbackHttpClient.newBuilder()
        .callTimeout(3, TimeUnit.SECONDS)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    private fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> =
        headers.mapNotNull { (rawKey, rawValue) ->
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isBlank() || value.isBlank() || key.lowercase() in controlledHeaders) {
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

private fun Request.publicHeadersOnly(): Request = newBuilder().apply {
    for (name in headers.names()) {
        if (!isPublicMediaHeader(name)) removeHeader(name)
    }
}.build()

internal class MediaSourceOrigin(
    private val origin: HttpUrl,
    private val allowHttp: () -> Boolean = { false },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (origin.isHttps && !request.url.isHttps && !request.permitsHttpPlayback(allowHttp)) {
            throw MediaTransportException("Insecure media resource")
        }
        return chain.proceed(if (origin.sameMediaOrigin(request.url)) request else request.publicHeadersOnly())
    }
}

private fun Request.permitsHttpPlayback(allowHttp: () -> Boolean): Boolean =
    (method == "GET" || method == "HEAD") && allowHttp()

internal class MediaTransportException(message: String) : ProtocolException(message)

/** Based on the origin restrictions of NuvioTV Plus C12. Redirects are validated before connecting. */
internal class MediaRedirects(
    private val allowHttp: () -> Boolean = { false },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request().let { initial ->
            val unsafe = initial.headers.names().filter { it.lowercase() in transportHeaders }
            if (unsafe.isEmpty()) initial else initial.newBuilder().apply {
                unsafe.forEach { removeHeader(it) }
            }.build()
        }
        repeat(MAX_REDIRECTS + 1) { hop ->
            val response = chain.proceed(request)
            if (response.code !in redirectCodes) return response
            val location = response.header("Location") ?: return response
            response.close()
            val target = request.url.resolve(location)
                ?: throw MediaTransportException("Invalid media redirect")
            if (request.url.isHttps && !target.isHttps) {
                if (!request.permitsHttpPlayback(allowHttp)) {
                    throw MediaTransportException("Insecure media redirect")
                }
                if (target.encodedUsername.isNotEmpty() || target.encodedPassword.isNotEmpty()) {
                    throw MediaTransportException("Invalid media redirect")
                }
            }
            if (hop == MAX_REDIRECTS) throw MediaTransportException("Too many media redirects")
            if (request.method != "GET" && request.method != "HEAD") {
                throw MediaTransportException("Unsupported media redirect method")
            }
            val scoped = if (request.url.sameMediaOrigin(target)) request else request.publicHeadersOnly()
            request = scoped.newBuilder().url(target).build()
        }
        error("Unreachable redirect state")
    }

    private companion object {
        const val MAX_REDIRECTS = 8
        val redirectCodes = setOf(301, 302, 303, 307, 308)
    }
}
