package com.nuvio.app.core.network

import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xbill.DNS.Message
import org.xbill.DNS.Type

class CloudflareDnsCancellationTest {
    @Test fun aPartialAnswerCancelsOnlyItsSlowHttpCallAndLeavesTheRouteHealthy() {
        MockWebServer().use { server ->
            val slowStarted = CountDownLatch(1)
            val otherStarted = CountDownLatch(2)
            val releaseOther = CountDownLatch(1)
            val slowFailed = CountDownLatch(1)
            val cancelled = ConcurrentLinkedQueue<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val wire = request.body.readByteArray()
                    val question = Message(wire).question
                    when (question.name.toString()) {
                        "partial.example." -> {
                            if (question.type == Type.AAAA) {
                                slowStarted.countDown()
                                return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                            }
                            if (!slowStarted.await(2, TimeUnit.SECONDS)) return MockResponse().setResponseCode(503)
                        }
                        "other.example." -> {
                            otherStarted.countDown()
                            if (!releaseOther.await(3, TimeUnit.SECONDS)) return MockResponse().setResponseCode(503)
                        }
                    }
                    return MockResponse().setHeader("Content-Type", "application/dns-message")
                        .setBody(Buffer().write(dnsReply(wire, ttl = 90)))
                }
            }
            val client = OkHttpClient.Builder().retryOnConnectionFailure(false)
                .eventListener(object : EventListener() {
                    override fun canceled(call: Call) { cancelled.add(questionKey(call)) }
                    override fun callFailed(call: Call, ioe: IOException) {
                        if (questionKey(call) == "partial.example./${Type.AAAA}") slowFailed.countDown()
                    }
                }).build()
            val endpoint = server.url("/dns-query").toString()
            val fallback = OkHttpClient.Builder().addInterceptor { throw AssertionError("unexpected fallback route") }.build()
            val dns = CloudflareDns.withTransport(listOf(client, fallback, fallback, fallback), endpoint)
            val callers = Executors.newSingleThreadExecutor()
            try {
                val other = callers.submit<List<InetAddress>> { dns.lookup("other.example") }
                assertTrue(otherStarted.await(2, TimeUnit.SECONDS))
                assertEquals(listOf(4), dns.lookup("partial.example").map { it.address.size })
                assertTrue(slowFailed.await(2, TimeUnit.SECONDS))
                releaseOther.countDown()
                assertEquals(listOf(4, 16), other.get(2, TimeUnit.SECONDS).map { it.address.size })
                assertEquals(listOf("partial.example./${Type.AAAA}"), cancelled.toList())
                assertEquals(4, server.requestCount)
                assertEquals(listOf(4), dns.lookup("partial.example").map { it.address.size })
                assertEquals(4, server.requestCount)
                assertEquals(listOf(4, 16), dns.lookup("fresh.example").map { it.address.size })
                assertEquals(6, server.requestCount)
                assertEquals(0, client.dispatcher.runningCallsCount())
            } finally {
                releaseOther.countDown()
                dns.close()
                callers.shutdownNow()
            }
        }
    }

    private fun questionKey(call: Call): String {
        val body = Buffer()
        checkNotNull(call.request().body).writeTo(body)
        val question = Message(body.readByteArray()).question
        return "${question.name}/${question.type}"
    }
}
