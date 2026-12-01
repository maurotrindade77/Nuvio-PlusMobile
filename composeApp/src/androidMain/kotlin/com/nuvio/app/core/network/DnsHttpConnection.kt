package com.nuvio.app.core.network

import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * OkHttp bridge for the Android HTTP readers that use the URLConnection API.
 * Adapted from NvAndroidNetwork in Nuvio Native Legacy by Mauro Trindade (GPL-3.0).
 */
internal class DnsHttpConnection(
    url: URL,
    private val baseClient: OkHttpClient,
) : HttpURLConnection(url) {
    private var response: Response? = null
    private var disconnected = false

    private fun execute(): Response {
        response?.let { return it }
        if (disconnected) throw IOException("Connection closed")
        val request = Request.Builder().url(url.toString()).method(requestMethod, null)
        for ((name, values) in requestProperties) {
            for (value in values) request.addHeader(name, value)
        }
        connected = true
        val client = baseClient.newBuilder()
            .connectTimeout(connectTimeout.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(readTimeout.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(instanceFollowRedirects)
            .followSslRedirects(instanceFollowRedirects)
            .build()
        return client.newCall(request.build()).execute().also { response = it }
    }

    override fun connect() {
        execute()
    }

    override fun disconnect() {
        disconnected = true
        response?.close()
        response = null
    }

    override fun usingProxy() = false
    override fun getResponseCode() = execute().code
    override fun getResponseMessage() = execute().message
    override fun getHeaderField(name: String?) = name?.let { execute().header(it) }
    override fun getContentLengthLong() = getHeaderFieldLong("Content-Length", -1L)
    override fun getInputStream(): InputStream {
        val result = execute()
        if (result.code == HTTP_NOT_FOUND) throw FileNotFoundException(url.toString())
        if (result.code >= HTTP_BAD_REQUEST) throw IOException("HTTP ${result.code}")
        return result.body.byteStream()
    }
}
