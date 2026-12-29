package com.nuvio.app.features.addons

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.auth.findCause
import com.nuvio.app.core.diagnostics.SentryNetworkBreadcrumbInterceptor
import com.nuvio.app.core.network.API_RESPONSE_MAX_BYTES
import com.nuvio.app.core.network.CloudflareDns
import com.nuvio.app.core.network.NetworkErrorInterceptor
import com.nuvio.app.core.network.withAppDns
import com.nuvio.app.features.player.LiveLookupKey
import com.nuvio.app.features.player.MediaTransportException
import com.nuvio.app.features.player.PlaybackHttpConfiguration
import com.nuvio.app.features.player.PlaybackHttpPolicy
import com.nuvio.app.features.player.PlaybackHttpScope
import com.nuvio.app.features.player.PlaybackSourceRequest
import com.nuvio.app.features.player.PlayerPlaybackNetworking
import com.nuvio.app.features.player.label
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.dns_resolution_error
import nuvio.composeapp.generated.resources.network_empty_response_body
import nuvio.composeapp.generated.resources.network_request_failed_http
import org.jetbrains.compose.resources.getString
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Proxy
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlin.coroutines.resumeWithException
import kotlin.text.Charsets
import java.util.concurrent.TimeUnit

actual object AddonStorage {
    private const val preferencesName = "nuvio_addons"
    private const val addonUrlsKey = "installed_manifest_urls"
    private const val addonEnabledStatesKey = "installed_manifest_enabled_states"
    private const val pendingEditsKey = "pending_addon_edits"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadInstalledAddonUrls(profileId: Int): List<String> =
        preferences
            ?.getString("${addonUrlsKey}_$profileId", null)
            .orEmpty()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

    actual fun saveInstalledAddonUrls(profileId: Int, urls: List<String>) {
        preferences
            ?.edit()
            ?.putString("${addonUrlsKey}_$profileId", urls.joinToString(separator = "\n"))
            ?.apply()
    }

    actual fun loadAddonEnabledStates(profileId: Int): Map<String, Boolean> =
        preferences
            ?.getString("${addonEnabledStatesKey}_$profileId", null)
            .orEmpty()
            .lineSequence()
            .mapNotNull(::parseEnabledStateLine)
            .toMap()

    actual fun saveAddonEnabledStates(profileId: Int, states: Map<String, Boolean>) {
        val payload = states.entries.joinToString(separator = "\n") { (url, enabled) ->
            "$url\t$enabled"
        }
        preferences
            ?.edit()
            ?.putString("${addonEnabledStatesKey}_$profileId", payload)
            ?.apply()
    }

    actual fun loadPendingEdits(profileId: Int): String? =
        preferences?.getString("${pendingEditsKey}_$profileId", null)

    actual fun savePendingEdits(profileId: Int, payload: String?) {
        preferences?.edit()?.putString("${pendingEditsKey}_$profileId", payload)?.apply()
    }
}

private fun parseEnabledStateLine(line: String): Pair<String, Boolean>? {
    val url = line.substringBefore("\t").trim().takeIf { it.isNotEmpty() } ?: return null
    val rawEnabled = line.substringAfter("\t", "true").trim().lowercase()
    val enabled = when (rawEnabled) {
        "false" -> false
        else -> true
    }
    return url to enabled
}

internal object AddonHttpClientProvider {
    private const val cacheSizeBytes = 50L * 1024L * 1024L
    private var client = buildAddonHttpClient()

    fun initialize(context: Context) {
        if (client.cache != null) return
        client = buildAddonHttpClient(
            cache = Cache(
                directory = File(context.cacheDir, "addon_http"),
                maxSize = cacheSizeBytes,
            ),
        )
    }

    fun get(): OkHttpClient = client
}

private fun buildAddonHttpClient(cache: Cache? = null): OkHttpClient =
    OkHttpClient.Builder()
        .withAppDns(preferIpv4 = true)
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addInterceptor(NetworkErrorInterceptor())
        .addInterceptor(SentryNetworkBreadcrumbInterceptor(omitResource = true))
        .proxy(Proxy.NO_PROXY)
        .apply {
            if (cache != null) {
                cache(cache)
            }
        }
        .build()

private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

private data class LimitedReadResult(
    val bytes: ByteArray,
    val truncated: Boolean,
)

private fun requestAllowsBody(method: String): Boolean =
    when (method.uppercase()) {
        "POST", "PUT", "PATCH", "DELETE" -> true
        else -> false
    }

private fun Map<String, String>.withoutAcceptEncoding(): Map<String, String> =
    entries
        .filterNot { (key, _) -> key.equals("Accept-Encoding", ignoreCase = true) }
        .associate { (key, value) -> key to value }

private fun Map<String, String>.getHeaderIgnoreCase(name: String): String? =
    entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }?.value

private fun readAtMostBytes(stream: InputStream, maxBytes: Int): LimitedReadResult {
    val out = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
    val buffer = ByteArray(8 * 1024)
    var remaining = maxBytes
    var truncated = false

    while (remaining > 0) {
        val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
        if (read <= 0) break
        out.write(buffer, 0, read)
        remaining -= read
    }

    if (remaining == 0) {
        truncated = stream.read() != -1
    }

    return LimitedReadResult(out.toByteArray(), truncated)
}

private fun readResponseBodyLimited(body: ResponseBody?, maxBytes: Int): String {
    if (body == null) return ""
    val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    val readResult = body.byteStream().use { stream ->
        readAtMostBytes(stream, maxBytes.coerceAtLeast(0))
    }

    val decoded = try {
        String(readResult.bytes, charset)
    } catch (_: Exception) {
        String(readResult.bytes, Charsets.UTF_8)
    }

    return if (readResult.truncated) "$decoded\n...[truncated]" else decoded
}

private fun readResponseBody(body: ResponseBody?): String =
    readResponseBodyLimited(body, API_RESPONSE_MAX_BYTES)

private suspend fun <T> Call.awaitResponse(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!continuation.isActive) return
                        read(it)
                    }
                }
                continuation.resumeWith(result)
            }
        })
    }

private suspend fun executeTextRequest(
    method: String,
    url: String,
    headers: Map<String, String> = emptyMap(),
    body: String = "",
    client: OkHttpClient = AddonHttpClientProvider.get(),
    installed: Boolean = false,
): String = withContext(Dispatchers.IO) {
    val normalizedMethod = method.uppercase()
    val sanitizedHeaders = headers.withoutAcceptEncoding()
    val builder = Request.Builder().url(url)
    sanitizedHeaders.forEach { (key, value) ->
        builder.header(key, value)
    }

    val request = if (requestAllowsBody(normalizedMethod)) {
        val contentType = sanitizedHeaders.getHeaderIgnoreCase("Content-Type")
            ?: if (normalizedMethod == "POST") "application/x-www-form-urlencoded" else "application/json"
        // Preserve exact media type and avoid implicit charset rewriting used in signed APIs like MovieBox.
        val requestBody = body.toByteArray(Charsets.UTF_8).toRequestBody(contentType.toMediaType())
        builder.method(normalizedMethod, requestBody)
    } else {
        builder.method(normalizedMethod, null)
    }.build()

    try {
        val (code, payload, pauseMs) = client.newCall(request).awaitResponse { response ->
            val pause = if (installed && response.code in listOf(429, 503)) {
                com.nuvio.app.features.player.retryAfterDelayMs(
                    response.header("Retry-After"), System.currentTimeMillis(),
                )
            } else null
            Triple(response.code, readResponseBody(response.body), pause ?: 0L)
        }
        if (code !in 200..299) {
            val message = getString(Res.string.network_request_failed_http, code)
            if (installed) throw AddonHttpFailure(code, message, pauseMs)
            error(message)
        }
        if (payload.isBlank()) error(getString(Res.string.network_empty_response_body))
        payload
    } catch (error: IOException) {
        throw error.localizedDnsFailure()
    }
}

internal actual suspend fun readInstalledAddon(url: String, forceRefresh: Boolean): String =
    executeTextRequest(
        method = "GET",
        url = url,
        headers = buildMap {
            put("Accept", "application/json")
            if (forceRefresh) put("Cache-Control", "no-cache")
        },
        installed = true,
        client = installedAddonTraffic.protect(
            AddonHttpClientProvider.get(),
            stream = false,
            access = coroutineContext[AddonAccess] ?: AddonAccess.forRequest(url),
        ),
    )

actual suspend fun httpGetText(url: String): String =
    executeTextRequest(
        method = "GET",
        url = url,
        headers = mapOf("Accept" to "application/json"),
    )

actual suspend fun httpPostJson(url: String, body: String): String =
    executeTextRequest(
        method = "POST",
        url = url,
        headers = mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
        ),
        body = body,
    )

actual suspend fun httpGetTextWithHeaders(
    url: String,
    headers: Map<String, String>,
): String =
    executeTextRequest(
        method = "GET",
        url = url,
        headers = mapOf("Accept" to "application/json") + headers,
    )

actual suspend fun httpPostJsonWithHeaders(
    url: String,
    body: String,
    headers: Map<String, String>,
): String =
    executeTextRequest(
        method = "POST",
        url = url,
        headers = mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
        ) + headers,
        body = body,
    )

actual suspend fun httpRequestRaw(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    followRedirects: Boolean,
    maxResponseBodyBytes: Int,
    bodyBytes: ByteArray?,
): RawHttpResponse =
    withContext(Dispatchers.IO) {
        val normalizedMethod = method.uppercase()
        val sanitizedHeaders = headers.withoutAcceptEncoding()
        val builder = Request.Builder().url(url)
        sanitizedHeaders.forEach { (key, value) ->
            builder.header(key, value)
        }

        val request = if (requestAllowsBody(normalizedMethod)) {
            val contentType = sanitizedHeaders.getHeaderIgnoreCase("Content-Type")
                ?: if (normalizedMethod == "POST") "application/x-www-form-urlencoded" else "application/json"
            val requestBody = (bodyBytes ?: body.toByteArray(Charsets.UTF_8))
                .toRequestBody(contentType.toMediaType())
            builder.method(normalizedMethod, requestBody)
        } else {
            builder.method(normalizedMethod, null)
        }.build()

        val policy = coroutineContext[PlaybackSourceRequest]?.policy
        val scope = policy?.let { PlaybackHttpScope(it, temporaryConsentAllowed = false) }
        val client = if (scope != null && followRedirects) {
            PlayerPlaybackNetworking.addonStreamsClient(scope)
        } else if (followRedirects) {
            AddonHttpClientProvider.get()
        } else {
            AddonHttpClientProvider.get().newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        }

        val revocation = scope?.let { active ->
            launch {
                PlaybackHttpPolicy.state.first { it != policy }
                active.close()
            }
        }
        try {
            scope?.ensureCurrent()
            val responseValue = client.newCall(request).awaitResponse { response ->
                val contentType = response.body?.contentType()
                val readResult = response.body?.byteStream()?.use { stream ->
                    readAtMostBytes(stream, maxResponseBodyBytes.coerceAtLeast(0))
                } ?: LimitedReadResult(ByteArray(0), truncated = false)
                val charset = contentType?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                val decoded = runCatching { String(readResult.bytes, charset) }
                    .getOrElse { String(readResult.bytes, Charsets.UTF_8) }
                RawHttpResponse(
                    status = response.code,
                    statusText = response.message,
                    url = response.request.url.toString(),
                    body = if (readResult.truncated) "$decoded\n...[truncated]" else decoded,
                    bodyBytes = readResult.bytes,
                    headers = response.headers.toMultimap().mapValues { (_, values) ->
                        values.joinToString(",")
                    }.mapKeys { (name, _) ->
                        name.lowercase()
                    },
                )
            }
            scope?.ensureCurrent()
            responseValue
        } catch (error: IOException) {
            throw error.localizedDnsFailure()
        } finally {
            revocation?.cancel()
            scope?.close()
        }
    }

private suspend fun IOException.localizedDnsFailure(): IOException =
    if (findCause<CloudflareDns.LookupFailure>() != null) {
        IOException(getString(Res.string.dns_resolution_error), this)
    } else {
        this
    }

private suspend fun <T> OkHttpClient.awaitStream(
    request: Request,
    demand: StreamDemand?,
    read: (Response) -> T,
): T {
    while (true) {
        demand?.awaitReader()
        try {
            return newCall(request).awaitResponse(read)
        } catch (_: StreamNotSent) {
            // The network interceptor rejected a queued lookup before its first
            // exchange. Only a returning reader may send it. All other errors propagate.
            checkNotNull(demand)
        }
    }
}

internal actual suspend fun fetchPlaybackAddonStreamsResponse(
    url: String,
    forceRefresh: Boolean,
    configuration: PlaybackHttpConfiguration,
): String = coroutineScope {
    val scope = PlaybackHttpScope(configuration, temporaryConsentAllowed = false)
    val revocation = launch {
        PlaybackHttpPolicy.state.first { it != configuration }
        scope.close()
    }
    try {
        scope.ensureCurrent()
        val preview = coroutineContext[LiveLookupKey] != null
        val freshness = coroutineContext[StreamFreshness]
        val demand = freshness?.demand
        demand?.supported?.value = true
        val request = Request.Builder().url(url).header("Accept", "application/json").apply {
            if (demand != null) tag(StreamExchange::class.java, StreamExchange())
            if (preview) header("Cache-Control", "no-cache, no-store")
            else if (forceRefresh) header("Cache-Control", "no-cache")
        }.build()
        val client = installedAddonTraffic.protect(
            PlayerPlaybackNetworking.addonStreamsClient(scope),
            stream = true,
            demand = demand,
            access = coroutineContext[AddonAccess] ?: AddonAccess.forRequest(url),
        ).newBuilder()
            .cache(AddonHttpClientProvider.get().cache)
            .build()
        val (code, payload) =
            client.awaitStream(request, demand) { response ->
                if (preview && response.code in listOf(429, 503)) {
                    val pause = com.nuvio.app.features.player.retryAfterDelayMs(
                        response.header("Retry-After"), System.currentTimeMillis(),
                    ) ?: if (response.code == 429) 1_000L else 0L
                    if (pause > 0) throw AddonDeferred(response.code, pause)
                }
                if (preview && (response.networkResponse?.code !in 200..299 || response.header("Retry-After") != null)) {
                    throw IOException("Live renewal requires a fresh response")
                }
                if (freshness != null && !preview && response.code == 200) {
                    val policy = response.cacheControl
                    val age = response.header("Age")?.toLongOrNull() ?: 0L
                    if (!policy.noStore && !policy.noCache && policy.maxAgeSeconds > 0 &&
                        response.header("Vary") == null && response.priorResponse == null &&
                        age in 0L until policy.maxAgeSeconds.toLong()
                    ) {
                        val received = response.receivedResponseAtMillis
                        val dated = response.headers.getDate("Date")?.time ?: received
                        val ageMs = maxOf(age * 1000L, received - dated) +
                            (received - response.sentRequestAtMillis).coerceAtLeast(0)
                        freshness.freshUntilMs = received + minOf(15_000L, policy.maxAgeSeconds * 1000L - ageMs)
                    }
                }
                response.code to readResponseBody(response.body)
            }
        scope.ensureCurrent()
        if (code !in 200..299) error(getString(Res.string.network_request_failed_http, code))
        if (payload.isBlank()) error(getString(Res.string.network_empty_response_body))
        payload
    } catch (failure: MediaTransportException) {
        throw IOException(getString(failure.reason.label()), failure)
    } catch (failure: IOException) {
        throw failure.localizedDnsFailure()
    } finally {
        revocation.cancel()
        scope.close()
    }
}
