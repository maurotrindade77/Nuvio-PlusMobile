package com.nuvio.app.core.network

import java.net.InetAddress
import java.net.Proxy
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class DnsHttpConnectionTest {
    @Test fun headAndRangeUseTheSelectedResolver() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Length", "1000"))
            server.enqueue(MockResponse().setResponseCode(206).setBody("test bytes"))
            val host = "video.example.invalid"
            val lookedUp = mutableListOf<String>()
            val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .dns { name ->
                    lookedUp.add(name)
                    listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                }
                .build()
            val url = server.url("/video").newBuilder().host(host).build().toUrl()

            val head = DnsHttpConnection(url, client).apply { requestMethod = "HEAD" }
            try {
                assertEquals(200, head.responseCode)
                assertEquals(1000L, head.contentLengthLong)
            } finally {
                head.disconnect()
            }

            val get = DnsHttpConnection(url, client).apply { setRequestProperty("Range", "bytes=8-17") }
            try {
                assertEquals(206, get.responseCode)
                assertEquals("test bytes", get.inputStream.bufferedReader().use { it.readText() })
            } finally {
                get.disconnect()
            }

            assertEquals("HEAD", server.takeRequest().method)
            assertEquals("bytes=8-17", server.takeRequest().getHeader("Range"))
            assertEquals(setOf(host), lookedUp.toSet())
        }
    }

    @Test fun manualRedirectKeepsTheLocationHeader() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/model"))
            val connection = DnsHttpConnection(server.url("/download").toUrl(), OkHttpClient()).apply {
                instanceFollowRedirects = false
            }
            try {
                assertEquals(302, connection.responseCode)
                assertEquals("/model", connection.getHeaderField("Location"))
                assertEquals(1, server.requestCount)
            } finally {
                connection.disconnect()
            }
        }
    }
}
