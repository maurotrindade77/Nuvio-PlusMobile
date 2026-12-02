package com.nuvio.app.core.network

// Adapted from Nuvio Native Legacy by Mauro Trindade (GPL-3.0), revision 8425838a2.

import com.nuvio.app.core.network.CloudflareDns.Probe
import com.nuvio.app.core.network.CloudflareDns.QueryReport
import com.nuvio.app.core.network.CloudflareDns.QueryStatus
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xbill.DNS.AAAARecord
import org.xbill.DNS.ARecord
import org.xbill.DNS.DClass
import org.xbill.DNS.Flags
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Rcode
import org.xbill.DNS.SOARecord
import org.xbill.DNS.Section
import org.xbill.DNS.Type

class CloudflareDnsTest {
    private val host = "stream.example"
    private val zone = Name.fromString("example.")
    private val resolvers = mutableListOf<CloudflareDns>()

    @After fun closeResolvers() { resolvers.forEach(CloudflareDns::close) }

    private fun resolver(
        send: (Int, ByteArray, Long) -> ByteArray,
        now: () -> Long = { System.nanoTime() / 1_000_000 },
        closeTransport: () -> Unit = {},
        maxActiveLookups: Int = 24,
        maxWaitingLookups: Int = 24,
        queueTimeoutMs: Long = 750L,
    ) = CloudflareDns(send, now, closeTransport, maxActiveLookups, maxWaitingLookups, queueTimeoutMs)
        .also(resolvers::add)

    private fun addresses(route: Int = 0) = QueryReport(QueryStatus.ADDRESSES, route)

    private fun assertRoutes(attempts: Iterable<Pair<Int, Int>>, routes: List<Int>) {
        assertEquals(routes, attempts.filter { it.second == Type.A }.map { it.first })
        assertEquals(routes, attempts.filter { it.second == Type.AAAA }.map { it.first })
    }

    private fun reply(
        query: ByteArray,
        code: Int = Rcode.NOERROR,
        ttl: Long = 3,
        empty: Boolean = false
    ): ByteArray {
        val sent = Message(query)
        val question = sent.question
        val result = Message(sent.header.id)
        result.header.setFlag(Flags.QR.toInt())
        result.header.rcode = code
        result.addRecord(question, Section.QUESTION)
        if (empty) return result.toWire()
        when (code) {
            Rcode.NOERROR -> if (question.type == Type.A) {
                result.addRecord(ARecord(question.name, DClass.IN, ttl,
                    InetAddress.getByAddress(byteArrayOf(10, 0, 0, 5))), Section.ANSWER)
            } else {
                result.addRecord(AAAARecord(question.name, DClass.IN, ttl,
                    InetAddress.getByAddress(ByteArray(16).also { it[0] = 0x20; it[15] = 5 })), Section.ANSWER)
            }
            Rcode.NXDOMAIN -> result.addRecord(SOARecord(zone, DClass.IN, ttl, zone, zone,
                1, 1, 1, 1, 2), Section.AUTHORITY)
        }
        return result.toWire()
    }

    @Test fun ipv4BootstrapCanReturnBothFamiliesAndCacheExpires() {
        var now = 0L
        val attempts = ConcurrentLinkedQueue<Pair<Int, Int>>()
        val dns = resolver({ endpoint, q, _ ->
            attempts += endpoint to Message(q).question.type
            reply(q)
        }, { now })
        assertEquals(listOf(4, 16), dns.lookup(host).map { it.address.size })
        now = 2999
        assertEquals(2, dns.lookup("STREAM.example.").size)
        assertRoutes(attempts, listOf(0))
        now = 3000
        dns.lookup(host)
        assertEquals(4, attempts.size)
    }

    @Test fun eachDiagnosticRefreshesBothFamiliesEvenWhenLookupIsCached() {
        val attempts = ConcurrentLinkedQueue<Pair<Int, Int>>()
        val dns = resolver({ endpoint, query, _ ->
            val question = Message(query).question
            assertEquals("example.com.", question.name.toString())
            attempts += endpoint to question.type
            reply(query)
        }, { 0L })

        dns.lookup(CloudflareDns.PROBE_HOST)
        assertEquals(Probe(addresses(), addresses()), dns.probe())
        assertEquals(Probe(addresses(), addresses()), dns.probe())
        dns.lookup(CloudflareDns.PROBE_HOST)

        assertRoutes(attempts, listOf(0, 0, 0))
    }

    @Test fun diagnosticReportsTheRouteForEachFamilyAndRetriesOnTheNextTest() {
        var primaryAaaaFails = true
        val dns = resolver({ endpoint, query, _ ->
            if (primaryAaaaFails && endpoint == 0 && Message(query).question.type == Type.AAAA)
                throw SocketTimeoutException()
            reply(query)
        }, { 0L })

        assertEquals(Probe(addresses(), addresses(1)), dns.probe())
        primaryAaaaFails = false
        assertEquals(Probe(addresses(), addresses()), dns.probe())
    }

    @Test fun diagnosticReportsMissingFamiliesWithoutFallbackToSystemDns() {
        var answerIpv4 = true
        val dns = resolver({ _, query, _ ->
            if (answerIpv4 && Message(query).question.type == Type.A) reply(query)
            else throw ConnectException()
        }, { 0L })

        assertEquals(Probe(addresses()), dns.probe())
        answerIpv4 = false
        assertEquals(Probe(), dns.probe())
    }

    @Test fun diagnosticDistinguishesDnsReplyWithoutAddressesAndReportsElapsedTime() {
        val dns = resolver(send = { _, query, _ ->
            Thread.sleep(12)
            reply(query, empty = Message(query).question.type == Type.AAAA)
        })

        val result = dns.probe()
        assertEquals(QueryStatus.ADDRESSES, result.a.status)
        assertEquals(QueryStatus.NO_ADDRESSES, result.aaaa.status)
        assertEquals(0, result.aaaa.route)
        assertTrue(result.a.elapsedMs >= 10 && result.aaaa.elapsedMs >= 10)
        assertTrue(result.elapsedMs >= maxOf(result.a.elapsedMs, result.aaaa.elapsedMs))
    }

    @Test fun primaryConnectionFailureReadTimeoutAndHttpFailureUseAlternate() {
        for (error in listOf(ConnectException(), SocketTimeoutException(), IOException("HTTP 503"))) {
            val attempts = ConcurrentLinkedQueue<Pair<Int, Int>>()
            val dns = resolver({ endpoint, q, timeout ->
                attempts += endpoint to Message(q).question.type
                assertTrue(timeout in 1..1000)
                if (endpoint == 0) throw error
                reply(q)
            })
            assertEquals(2, dns.lookup(host).size)
            assertRoutes(attempts, listOf(0, 1))
        }
    }

    @Test fun ipv6RouteStillResolvesBothFamiliesIfIpv4IsUnavailable() {
        val attempts = ConcurrentLinkedQueue<Pair<Int, Int>>()
        val dns = resolver({ endpoint, q, _ ->
            attempts += endpoint to Message(q).question.type
            if (endpoint < 2) throw ConnectException()
            reply(q)
        })
        assertEquals(2, dns.lookup(host).size)
        assertRoutes(attempts, listOf(0, 1, 2))
    }

    @Test fun dnsServfailTriesAlternateButNxdomainDoesNot() {
        val attempts = ConcurrentLinkedQueue<Pair<Int, Int>>()
        var now = 0L
        val dns = resolver({ endpoint, q, _ ->
            attempts += endpoint to Message(q).question.type
            reply(q, if (endpoint == 0) Rcode.SERVFAIL else Rcode.NXDOMAIN)
        }, { now })
        val missing = assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
        assertTrue(missing !is CloudflareDns.Unavailable)
        assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
        assertRoutes(attempts, listOf(0, 1))
        now = 2000
        assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
        assertRoutes(attempts, listOf(0, 1, 0, 1))
    }

    @Test fun allRoutesFailWithoutSystemFallbackOrRepeatedWait() {
        var now = 0L
        val attempts = ConcurrentLinkedQueue<Pair<Int, Int>>()
        val dns = resolver({ endpoint, query, _ ->
            attempts += endpoint to Message(query).question.type
            throw SocketTimeoutException()
        }, { now })
        // A system resolver would know this name. The strict resolver must
        // still report failure after exhausting its four Cloudflare routes.
        assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("example.com") }
        assertRoutes(attempts, listOf(0, 1, 2, 3))
        assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("example.com") }
        assertEquals(8, attempts.size)
        now += 15001
        assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("example.com") }
        assertEquals(16, attempts.size)
    }

    @Test fun aMismatchedTransactionIdTriesTheNextRouteForEachFamily() {
        val dns = resolver(send = { route, query, _ ->
            val wire = reply(query)
            if (route == 0) wire[0] = (wire[0].toInt() xor 1).toByte()
            wire
        }, now = { 0L })

        assertEquals(Probe(addresses(1), addresses(1)), dns.probe())
    }

    @Test fun theLastIpv6RouteCanReturnBothFamilies() {
        val dns = resolver(send = { route, query, _ ->
            if (route < 3) throw ConnectException()
            reply(query)
        }, now = { 0L })

        assertEquals(Probe(addresses(3), addresses(3)), dns.probe())
    }

    @Test fun validEmptyAnswersStopFailoverAndReportBothRoutes() {
        val routes = ConcurrentLinkedQueue<Int>()
        val dns = resolver(send = { endpoint, query, _ ->
            routes.add(endpoint)
            reply(query, empty = true)
        }, now = { 0L })

        val empty = QueryReport(QueryStatus.NO_ADDRESSES, 0)
        assertEquals(Probe(empty, empty), dns.probe())
        assertEquals(listOf(0, 0), routes.toList())
    }

    @Test fun theFirstUsableFamilyReturnsWhileTheOtherIsStillWaiting() {
        for (fastType in listOf(Type.A, Type.AAAA)) {
            val started = CountDownLatch(2)
            val blocked = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
            val dns = resolver(send = { _, query, _ ->
                started.countDown()
                assertTrue(started.await(2, TimeUnit.SECONDS))
                if (Message(query).question.type != fastType) {
                    try {
                        assertTrue(blocked.await(5, TimeUnit.SECONDS))
                    } catch (error: InterruptedException) {
                        cancelled.countDown()
                        throw error
                    }
                }
                reply(query)
            })
            try {
                val address = dns.lookup(host).single()
                assertEquals(if (fastType == Type.A) 4 else 16, address.address.size)
                assertTrue(cancelled.await(2, TimeUnit.SECONDS))
            } finally {
                blocked.countDown()
            }
        }
    }

    @Test fun diagnosticIdentifiesTimeoutWithoutCombiningItWithAnEmptyReply() {
        val dns = resolver(send = { _, query, _ ->
            if (Message(query).question.type == Type.A) throw SocketTimeoutException()
            reply(query, empty = true)
        }, now = { 0L })

        val result = dns.probe()
        assertEquals(QueryReport(QueryStatus.TIMEOUT), result.a)
        assertEquals(QueryReport(QueryStatus.NO_ADDRESSES, 0), result.aaaa)
    }

    @Test fun aQueuedHostnameRunsWhenASlotOpensAndTheQueueHasALimit() {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val callers = Executors.newFixedThreadPool(2)
        val dns = resolver(send = { _, query, _ ->
            if (Message(query).question.name.toString() == "$host.") {
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
            }
            reply(query)
        }, maxActiveLookups = 1, maxWaitingLookups = 1, queueTimeoutMs = 2500L)

        try {
            val active = callers.submit<List<InetAddress>> { dns.lookup(host) }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val queuedCaller = CountDownLatch(1)
            val queued = callers.submit<List<InetAddress>> {
                queuedCaller.countDown()
                dns.lookup("queued.example")
            }
            assertTrue(queuedCaller.await(2, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { queued.get(100, TimeUnit.MILLISECONDS) }
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("overflow.example") }
            release.countDown()
            assertEquals(2, active.get(2, TimeUnit.SECONDS).size)
            assertEquals(2, queued.get(2, TimeUnit.SECONDS).size)
            assertEquals(2, dns.lookup("overflow.example").size)
        } finally {
            release.countDown()
            callers.shutdownNow()
        }
    }

    @Test fun waitingTooLongForASlotDoesNotCacheAResolutionFailure() {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val callers = Executors.newSingleThreadExecutor()
        val dns = resolver(send = { _, query, _ ->
            if (Message(query).question.name.toString() == "$host.") {
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
            }
            reply(query)
        }, maxActiveLookups = 1, maxWaitingLookups = 1, queueTimeoutMs = 50L)

        try {
            val active = callers.submit<List<InetAddress>> { dns.lookup(host) }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("queued.example") }
            release.countDown()
            assertEquals(2, active.get(2, TimeUnit.SECONDS).size)
            assertEquals(2, dns.lookup("queued.example").size)
        } finally {
            release.countDown()
            callers.shutdownNow()
        }
    }

    @Test fun networkChangeAbortsAnActiveLookupAndItsWaiter() {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val callers = Executors.newFixedThreadPool(2)
        val session = AppDns.Session(true, createResolver = {
            resolver(send = { _, query, _ ->
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                reply(query)
            }, maxActiveLookups = 1, maxWaitingLookups = 1, queueTimeoutMs = 6000L)
        })

        try {
            val active = callers.submit<List<InetAddress>> { session.dns.lookup(host) }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val waiting = callers.submit<List<InetAddress>> { session.dns.lookup("queued.example") }
            assertThrows(TimeoutException::class.java) { waiting.get(100, TimeUnit.MILLISECONDS) }
            session.networkChanged()
            for (lookup in listOf(active, waiting)) {
                val failure = assertThrows(ExecutionException::class.java) { lookup.get(2, TimeUnit.SECONDS) }
                assertTrue(failure.cause is CloudflareDns.Unavailable)
            }
            release.countDown()
            assertEquals(2, session.dns.lookup(host).size)
        } finally {
            release.countDown()
            callers.shutdownNow()
        }
    }

    @Test fun sessionInvalidatesCacheAndAReopenedDefaultSessionUsesTheSystemResolver() {
        val wireCalls = AtomicInteger()
        var closes = 0
        var systemCalls = 0
        val systemDns = object : okhttp3.Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                systemCalls++
                return listOf(InetAddress.getByName("::1"), InetAddress.getByName("127.0.0.1"))
            }
        }
        val createResolver = {
            resolver(send = { _, query, _ ->
                wireCalls.incrementAndGet()
                reply(query)
            }, closeTransport = { closes++ })
        }
        val enabled = AppDns.Session(true, systemDns, createResolver)
        enabled.dns.lookup(host)
        enabled.dns.lookup(host)
        assertEquals(2, wireCalls.get())
        enabled.networkChanged()
        enabled.dns.lookup(host)
        assertEquals(1, closes)
        assertEquals(4, wireCalls.get())
        assertEquals(0, systemCalls)

        val disabled = AppDns.Session(false, systemDns, createResolver)
        disabled.test()
        assertEquals(DnsDiagnostic.Phase.IDLE, disabled.diagnostic.snapshots.value.phase)
        assertEquals("127.0.0.1", disabled.dns.lookup(host).first().hostAddress)
        assertEquals(4, wireCalls.get())
        assertEquals(1, systemCalls)
    }

    @Test fun closingARouteGenerationDiscardsCachedResults() {
        var closed = false
        val dns = resolver(send = { _, q, _ -> reply(q) }, closeTransport = { closed = true })
        assertEquals(2, dns.lookup(host).size)
        dns.close()
        assertTrue(closed)
        assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup(host) }
    }

    @Test fun literalsAndLoopbackSkipDnsQueries() {
        val dns = resolver({ _, _, _ -> throw AssertionError("unexpected DNS query") })
        assertEquals(1, dns.lookup("127.0.0.1").size)
        assertEquals(1, dns.lookup("[::1]").size)
        assertEquals(2, dns.lookup("localhost.").size)
    }
}
