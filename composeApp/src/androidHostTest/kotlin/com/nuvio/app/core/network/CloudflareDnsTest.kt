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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xbill.DNS.Message
import org.xbill.DNS.Rcode
import org.xbill.DNS.Type

class CloudflareDnsTest {
    private val host = "stream.example"
    private val resolvers = mutableListOf<CloudflareDns>()

    @After fun closeResolvers() { resolvers.forEach(CloudflareDns::close) }

    private fun resolver(
        send: (Int, ByteArray, Long) -> ByteArray,
        now: () -> Long = { System.nanoTime() / 1_000_000 },
        closeTransport: () -> Unit = {},
        maxActiveLookups: Int = 24,
        maxWaitingLookups: Int = 24,
        queueTimeoutMs: Long = 750L,
    ) = CloudflareDns(
        { route, wire, timeout, _ -> send(route, wire, timeout) },
        now, closeTransport, maxActiveLookups, maxWaitingLookups, queueTimeoutMs,
    )
        .also(resolvers::add)

    private fun addresses(route: Int = 0, ipv6: Boolean = false) = QueryReport(
        QueryStatus.ADDRESSES,
        route,
        addresses = listOf(if (ipv6) "2000:0:0:0:0:0:0:5" else "10.0.0.5"),
    )

    private fun assertRoutes(attempts: Iterable<Pair<Int, Int>>, routes: List<Int>) {
        assertEquals(routes, attempts.filter { it.second == Type.A }.map { it.first })
        assertEquals(routes, attempts.filter { it.second == Type.AAAA }.map { it.first })
    }

    @Test fun ipv4BootstrapCanReturnBothFamiliesAndCacheExpires() {
        var now = 0L
        val attempts = ConcurrentLinkedQueue<Pair<Int, Int>>()
        val dns = resolver({ endpoint, q, _ ->
            attempts += endpoint to Message(q).question.type
            dnsReply(q)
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
            dnsReply(query)
        }, { 0L })

        dns.lookup(CloudflareDns.PROBE_HOST)
        assertEquals(Probe(addresses(), addresses(ipv6 = true)), dns.probe())
        assertEquals(Probe(addresses(), addresses(ipv6 = true)), dns.probe())
        dns.lookup(CloudflareDns.PROBE_HOST)

        assertRoutes(attempts, listOf(0, 0, 0))
    }

    @Test fun agePrecedesLocalCeilingAndAppliesOnceToWholeChain() {
        fun check(seconds: Long, ttl: Long, age: List<String>, alias: Long? = null, negative: Boolean = false) {
            var now = 0L
            val count = AtomicInteger()
            val dns = CloudflareDns({ _, query, _, metadata ->
                count.incrementAndGet()
                metadata.ageSeconds = CloudflareDns.httpAge(age)
                dnsReply(query, ttl = ttl, cnameTtl = alias, soaMinimum = 40,
                    code = if (negative) Rcode.NXDOMAIN else Rcode.NOERROR)
            }, now = { now }).also(resolvers::add)
            fun lookup() {
                if (negative) assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
                else assertEquals(2, dns.lookup(host).size)
            }
            lookup()
            if (seconds > 0) {
                now = seconds * 1000 - 1
                lookup()
                assertEquals(2, count.get())
            }
            now = seconds * 1000
            lookup()
            assertEquals(4, count.get())
        }
        check(15, 60, listOf("45, 55", "59"))
        check(0, 60, listOf("60"))
        check(300, 600, listOf("250"))
        check(5, 60, listOf("15"), alias = 20)
        check(5, 60, listOf("35"), negative = true)
        check(60, 60, emptyList())
        check(60, 60, listOf("-2", "10"))
        check(0, 60, listOf("9".repeat(60)))
    }

    @Test fun ageAlsoAppliesToNodataAndPartialResults() {
        for (partial in listOf(false, true)) {
            var now = 0L
            val count = AtomicInteger()
            val dns = CloudflareDns({ _, wire, _, metadata ->
                metadata.ageSeconds = 35
                if (Message(wire).question.type == Type.A) count.incrementAndGet()
                if (partial) {
                    if (Message(wire).question.type == Type.AAAA) throw IOException()
                    dnsReply(wire, ttl = 37)
                } else {
                    Message(dnsReply(wire, ttl = 60, code = Rcode.NXDOMAIN, soaMinimum = 40)).apply {
                        header.rcode = Rcode.NOERROR
                    }.toWire()
                }
            }, now = { now }).also(resolvers::add)
            fun lookup() {
                if (partial) assertEquals(1, dns.lookup(host).size)
                else assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
            }
            lookup()
            now = if (partial) 1999L else 4999L
            lookup()
            assertEquals(1, count.get())
            now++
            lookup()
            assertEquals(2, count.get())
        }
    }

    @Test fun circularAliasIsRejectedAndNextRouteCanRecover() {
        val sent = AtomicInteger()
        val dns = resolver(send = { route, wire, _ ->
            sent.incrementAndGet()
            if (route == 0) {
                Message(dnsReply(wire, empty = true)).apply {
                    addRecord(org.xbill.DNS.CNAMERecord(question.name, question.dClass, 60, question.name),
                        org.xbill.DNS.Section.ANSWER)
                }.toWire()
            } else dnsReply(wire)
        })
        assertEquals(2, dns.lookup(host).size)
        assertEquals(4, sent.get())
    }

    @Test fun noSendFailureCannotOutliveFirstAvailableRoute() {
        var now = 0L
        val sent = AtomicInteger()
        val dns = resolver(send = { _, query, _ ->
            sent.incrementAndGet()
            if (now < 15000) throw IOException()
            dnsReply(query)
        }, now = { now })
        assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
        now = 14000
        assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
        assertEquals(8, sent.get())
        now = 15000
        assertEquals(2, dns.lookup(host).size)
        assertEquals(10, sent.get())
    }

    @Test fun concurrentRouteRecoveryImmediatelyUnblocksFailedAndSkippedNames() {
        val callers = Executors.newFixedThreadPool(2)
        val failing = CountDownLatch(2)
        val recovering = CountDownLatch(2)
        val fail = CountDownLatch(1)
        val recover = CountDownLatch(1)
        val sent = AtomicInteger()
        val dns = resolver(send = { endpoint, query, _ ->
            sent.incrementAndGet()
            if (Message(query).question.name.toString() == "recover.example.") {
                recovering.countDown()
                assertTrue(recover.await(5, TimeUnit.SECONDS))
            } else if (recover.count > 0) {
                if (endpoint == 0) {
                    failing.countDown()
                    assertTrue(fail.await(5, TimeUnit.SECONDS))
                }
                throw SocketTimeoutException()
            }
            dnsReply(query)
        }, now = { 0L })
        try {
            val first = callers.submit<List<InetAddress>> { dns.lookup(host) }
            assertTrue(failing.await(2, TimeUnit.SECONDS))
            val second = callers.submit<List<InetAddress>> { dns.lookup("recover.example") }
            assertTrue(recovering.await(2, TimeUnit.SECONDS))
            fail.countDown()
            assertTrue(assertThrows(ExecutionException::class.java) {
                first.get(2, TimeUnit.SECONDS)
            }.cause is CloudflareDns.Unavailable)
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("skipped.example") }
            assertEquals(10, sent.get())
            recover.countDown()
            assertEquals(2, second.get(2, TimeUnit.SECONDS).size)
            // No clock advance or Android network callback. The fresh replies
            // have already proved that the first endpoint is reachable again.
            assertEquals(2, dns.lookup(host).size)
            assertEquals(2, dns.lookup("skipped.example").size)
            assertEquals(14, sent.get())
        } finally {
            fail.countDown()
            recover.countDown()
            callers.shutdownNow()
        }
    }

    @Test fun outageBurstDoesNotDisplaceCachedAddressesOrAuthoritativeNegatives() {
        val sent = AtomicInteger()
        val dns = resolver(send = { _, query, _ ->
            sent.incrementAndGet()
            when (Message(query).question.name.toString()) {
                "stream.example." -> dnsReply(query)
                "missing.example." -> dnsReply(query, Rcode.NXDOMAIN)
                else -> throw ConnectException()
            }
        }, now = { 0L })
        fun checkCache() {
            assertEquals(2, dns.lookup(host).size)
            val negative = assertThrows(UnknownHostException::class.java) { dns.lookup("missing.example") }
            assertTrue(negative !is CloudflareDns.Unavailable)
        }
        checkCache()
        repeat(260) { index ->
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("asset-$index.example") }
        }
        checkCache()
        assertEquals(12, sent.get()) // Four valid replies and one round of failed connections.
    }

    @Test fun mixedFamilyNoDataDoesNotExtendTheMissingRouteCooldown() {
        for (missing in listOf(Type.A, Type.AAAA)) {
            var now = 0L
            val sent = AtomicInteger()
            val dns = resolver(send = { _, query, _ ->
                sent.incrementAndGet()
                when {
                    Message(query).question.type != missing -> dnsReply(query, empty = true)
                    now < 15_000 -> throw ConnectException()
                    else -> dnsReply(query)
                }
            }, now = { now })
            // All four routes failed for one family. An empty response for the
            // other family does not exclude a single-stack host.
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("first.example") }
            now = 14_999
            repeat(3) { assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup(host) } }
            assertEquals(6, sent.get())
            now = 15_000
            assertEquals(if (missing == Type.A) 4 else 16, dns.lookup(host).single().address.size)
            assertEquals(8, sent.get())
        }
    }

    @Test fun mixedFamilyNoDataUnblocksWhenAConcurrentQueryRestoresTheRoute() {
        val callers = Executors.newFixedThreadPool(2)
        val failing = CountDownLatch(1)
        val recovering = CountDownLatch(1)
        val fail = CountDownLatch(1)
        val recover = CountDownLatch(1)
        val sent = AtomicInteger()
        val dns = resolver(send = { endpoint, query, _ ->
            sent.incrementAndGet()
            val question = Message(query).question
            when {
                question.type == Type.AAAA -> dnsReply(query, empty = true)
                question.name.toString() == "recover.example." -> {
                    recovering.countDown()
                    assertTrue(recover.await(5, TimeUnit.SECONDS))
                    dnsReply(query)
                }
                recover.count > 0 -> {
                    if (endpoint == 0) {
                        failing.countDown()
                        assertTrue(fail.await(5, TimeUnit.SECONDS))
                    }
                    throw SocketTimeoutException()
                }
                else -> dnsReply(query)
            }
        }, now = { 0L })
        try {
            val first = callers.submit<List<InetAddress>> { dns.lookup(host) }
            assertTrue(failing.await(2, TimeUnit.SECONDS))
            val second = callers.submit<List<InetAddress>> { dns.lookup("recover.example") }
            assertTrue(recovering.await(2, TimeUnit.SECONDS))
            fail.countDown()
            assertTrue(assertThrows(ExecutionException::class.java) {
                first.get(2, TimeUnit.SECONDS)
            }.cause is CloudflareDns.Unavailable)
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup(host) }
            recover.countDown()
            assertEquals(4, second.get(2, TimeUnit.SECONDS).single().address.size)
            assertEquals(7, sent.get())
            assertEquals(4, dns.lookup(host).single().address.size)
            assertEquals(9, sent.get())
        } finally {
            fail.countDown()
            recover.countDown()
            callers.shutdownNow()
        }
    }

    @Test fun mixedFamilyServerFailureKeepsItsOwnBackoffAndNxDomainKeepsItsTtl() {
        for (negative in listOf(false, true)) {
            var now = 0L
            val sent = AtomicInteger()
            val dns = resolver(send = { _, query, _ ->
                sent.incrementAndGet()
                if (Message(query).question.type == Type.A) {
                    if (negative && now < 15_000) throw ConnectException()
                    if (now < 5_000) dnsReply(query, Rcode.SERVFAIL) else dnsReply(query)
                } else if (negative) {
                    dnsReply(query, Rcode.NXDOMAIN, ttl = 30, soaMinimum = 30)
                } else dnsReply(query, empty = true)
            }, now = { now })
            val failure = assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
            assertEquals(!negative, failure is CloudflareDns.Unavailable)
            now = if (negative) 15_000 else 4_999
            assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
            assertEquals(5, sent.get())
            now = if (negative) 30_000 else 5_000
            assertEquals(4, dns.lookup(host).single().address.size)
            assertEquals(7, sent.get())
        }
    }

    @Test fun serverFailureRetainsItsShortBackoffWhileOtherNamesStillWork() {
        var now = 0L
        val sent = AtomicInteger()
        val dns = resolver(send = { _, query, _ ->
            sent.incrementAndGet()
            if (Message(query).question.name.toString() == "stream.example." && now < 5000) {
                dnsReply(query, Rcode.SERVFAIL)
            } else dnsReply(query)
        }, now = { now })
        assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup(host) }
        assertEquals(2, dns.lookup("other.example").size)
        now = 4999
        assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup(host) }
        assertEquals(10, sent.get())
        now = 5000
        assertEquals(2, dns.lookup(host).size)
        assertEquals(12, sent.get())
    }

    @Test fun oldTimeoutCannotDisableARouteConfirmedByANewerQuery() {
        checkConcurrentRouteHealth(newerFails = false, finishOlderFirst = false)
    }

    @Test fun newerValidReplyClearsAnOlderTimeoutEvenIfBothStartedBeforeTheFailure() {
        checkConcurrentRouteHealth(newerFails = false, finishOlderFirst = true)
    }

    @Test fun anOlderSuccessDoesNotClearANewerFailureOrDisableTheOtherFamily() {
        checkConcurrentRouteHealth(newerFails = true, finishOlderFirst = false)
    }

    private fun checkConcurrentRouteHealth(newerFails: Boolean, finishOlderFirst: Boolean) {
        val callers = Executors.newFixedThreadPool(2)
        val started = List(2) { CountDownLatch(2) }
        val release = List(2) { CountDownLatch(1) }
        val names = listOf("older.example", "newer.example")
        val attempts = ConcurrentLinkedQueue<Pair<Int, Int>>()
        val dns = resolver(send = { endpoint, wire, _ ->
            val question = Message(wire).question
            val index = names.indexOf(question.name.toString().removeSuffix("."))
            if (index < 0) {
                attempts.add(endpoint to question.type)
            } else if (endpoint == 0) {
                // Hold both families so the 300 ms partial answer grace never starts.
                started[index].countDown()
                assertTrue(release[index].await(5, TimeUnit.SECONDS))
                if (question.type == Type.A && index == (if (newerFails) 1 else 0)) {
                    throw SocketTimeoutException()
                }
            }
            dnsReply(wire)
        }, now = { 0L })
        try {
            val queries = names.mapIndexed { i, name ->
                callers.submit<List<InetAddress>> { dns.lookup(name) }.also {
                    assertTrue(started[i].await(2, TimeUnit.SECONDS))
                }
            }
            for (i in if (finishOlderFirst) listOf(0, 1) else listOf(1, 0)) {
                release[i].countDown()
                assertEquals(2, queries[i].get(2, TimeUnit.SECONDS).size)
            }
            assertEquals(2, dns.lookup(host).size)
            assertEquals(if (newerFails) 1 else 0, attempts.single { it.second == Type.A }.first)
            assertEquals(0, attempts.single { it.second == Type.AAAA }.first)
        } finally {
            release.forEach { it.countDown() }
            callers.shutdownNow()
        }
    }

    @Test fun canonicalAddressAndSoaCacheLifetimesAreBounded() {
        for ((expectedTtl, nxdomain, cnameTtl) in listOf(
            Triple(300_000L, false, 500L),
            Triple(4_000L, false, 4L),
            Triple(60_000L, true, null),
        )) {
            var now = 0L
            val requests = AtomicInteger()
            val dns = resolver(send = { _, query, _ ->
                requests.incrementAndGet()
                dnsReply(query, code = if (nxdomain) Rcode.NXDOMAIN else Rcode.NOERROR,
                    ttl = 600, cnameTtl = cnameTtl, soaMinimum = 500)
            }, now = { now })
            fun lookup() {
                if (nxdomain) assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
                else assertEquals(2, dns.lookup(host).size)
            }
            lookup()
            now = expectedTtl - 1
            lookup()
            assertEquals(2, requests.get())
            now = expectedTtl
            lookup()
            assertEquals(4, requests.get())
        }
    }

    @Test fun diagnosticReportsTheRouteForEachFamilyAndRetriesOnTheNextTest() {
        var primaryAaaaFails = true
        val dns = resolver({ endpoint, query, _ ->
            if (primaryAaaaFails && endpoint == 0 && Message(query).question.type == Type.AAAA)
                throw SocketTimeoutException()
            dnsReply(query)
        }, { 0L })

        assertEquals(Probe(addresses(), addresses(1, ipv6 = true)), dns.probe())
        primaryAaaaFails = false
        assertEquals(Probe(addresses(), addresses(ipv6 = true)), dns.probe())
    }

    @Test fun diagnosticReportsMissingFamiliesWithoutFallbackToSystemDns() {
        var answerIpv4 = true
        val dns = resolver({ _, query, _ ->
            if (answerIpv4 && Message(query).question.type == Type.A) dnsReply(query)
            else throw ConnectException()
        }, { 0L })

        assertEquals(Probe(addresses()), dns.probe())
        answerIpv4 = false
        assertEquals(Probe(), dns.probe())
    }

    @Test fun diagnosticDistinguishesDnsReplyWithoutAddressesAndReportsElapsedTime() {
        val dns = resolver(send = { _, query, _ ->
            Thread.sleep(12)
            dnsReply(query, empty = Message(query).question.type == Type.AAAA)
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
                dnsReply(q)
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
            dnsReply(q)
        })
        assertEquals(2, dns.lookup(host).size)
        assertRoutes(attempts, listOf(0, 1, 2))
    }

    @Test fun dnsServfailTriesAlternateButNxdomainDoesNot() {
        val attempts = ConcurrentLinkedQueue<Pair<Int, Int>>()
        var now = 0L
        val dns = resolver({ endpoint, q, _ ->
            attempts += endpoint to Message(q).question.type
            dnsReply(q, if (endpoint == 0) Rcode.SERVFAIL else Rcode.NXDOMAIN)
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
            val wire = dnsReply(query)
            if (route == 0) wire[0] = (wire[0].toInt() xor 1).toByte()
            wire
        }, now = { 0L })

        assertEquals(Probe(addresses(1), addresses(1, ipv6 = true)), dns.probe())
    }

    @Test fun theLastIpv6RouteCanReturnBothFamilies() {
        val dns = resolver(send = { route, query, _ ->
            if (route < 3) throw ConnectException()
            dnsReply(query)
        }, now = { 0L })

        assertEquals(Probe(addresses(3), addresses(3, ipv6 = true)), dns.probe())
    }

    @Test fun validEmptyAnswersStopFailoverAndReportBothRoutes() {
        val routes = ConcurrentLinkedQueue<Int>()
        val dns = resolver(send = { endpoint, query, _ ->
            routes.add(endpoint)
            dnsReply(query, empty = true)
        }, now = { 0L })

        val empty = QueryReport(QueryStatus.NO_ADDRESSES, 0)
        assertEquals(Probe(empty, empty), dns.probe())
        assertEquals(listOf(0, 0), routes.toList())
    }

    @Test fun negativeGraceForValidatedNxDomainCancelsOnlyTheSlowFamily() {
        for (fastType in listOf(Type.A, Type.AAAA)) {
            var now = 0L
            val sent = AtomicInteger()
            val started = CountDownLatch(2)
            val release = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
            val caller = Executors.newSingleThreadExecutor()
            val dns = resolver(send = { route, wire, _ ->
                sent.incrementAndGet()
                assertEquals(0, route)
                val question = Message(wire).question
                if (question.name.toString() == "recovered.example." || now >= 5000) {
                    dnsReply(wire)
                } else {
                    started.countDown()
                    assertTrue(started.await(2, TimeUnit.SECONDS))
                    if (question.type != fastType) {
                        try {
                            assertTrue(release.await(5, TimeUnit.SECONDS))
                        } catch (error: InterruptedException) {
                            cancelled.countDown()
                            throw error
                        }
                    }
                    dnsReply(wire, Rcode.NXDOMAIN, ttl = 60, soaMinimum = 60)
                }
            }, now = { now })
            try {
                val lookup = caller.submit<UnknownHostException> {
                    assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
                }
                assertTrue(started.await(2, TimeUnit.SECONDS))
                assertTrue(lookup.get(2, TimeUnit.SECONDS) !is CloudflareDns.Unavailable)
                assertTrue(cancelled.await(2, TimeUnit.SECONDS))
                now = 4999
                assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
                assertEquals(2, sent.get())
                assertEquals(2, dns.lookup("recovered.example").size)
                assertEquals(4, sent.get())
                now = 5000
                assertEquals(2, dns.lookup(host).size)
                assertEquals(6, sent.get())
            } finally {
                release.countDown()
                caller.shutdownNow()
            }
        }
    }

    @Test fun negativeGraceDoesNotShortenNodataOrUncacheableNegatives() {
        val caller = Executors.newSingleThreadExecutor()
        try {
            for (index in 0..2) {
                val ready = CountDownLatch(2)
                val release = CountDownLatch(1)
                val dns = resolver(send = { _, wire, _ ->
                    ready.countDown()
                    if (Message(wire).question.type == Type.AAAA) {
                        assertTrue(release.await(3, TimeUnit.SECONDS))
                        dnsReply(wire)
                    } else when (index) {
                        0 -> dnsReply(wire, empty = true)
                        1 -> dnsReply(wire, Rcode.NXDOMAIN, empty = true)
                        else -> dnsReply(wire, Rcode.NXDOMAIN, soaMinimum = 0)
                    }
                })
                try {
                    val lookup = caller.submit<List<InetAddress>> { dns.lookup(host) }
                    assertTrue(ready.await(2, TimeUnit.SECONDS))
                    assertThrows(TimeoutException::class.java) { lookup.get(550, TimeUnit.MILLISECONDS) }
                    release.countDown()
                    assertEquals(16, lookup.get(2, TimeUnit.SECONDS).single().address.size)
                } finally {
                    release.countDown()
                }
            }
        } finally {
            caller.shutdownNow()
        }
    }

    @Test fun negativeGracePreservesConcurrentPositiveAnswersAndFullDiagnostics() {
        val dns = resolver(send = { _, wire, _ ->
            if (Message(wire).question.type == Type.A) dnsReply(wire, Rcode.NXDOMAIN)
            else dnsReply(wire)
        })
        assertEquals(16, dns.lookup(host).single().address.size)
        val diagnostic = dns.probe()
        assertEquals(QueryStatus.NO_ADDRESSES, diagnostic.a.status)
        assertEquals(QueryStatus.ADDRESSES, diagnostic.aaaa.status)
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
                dnsReply(query)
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
            dnsReply(query, empty = true)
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
            dnsReply(query)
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
            dnsReply(query)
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

    @Test fun closingTheResolverAbortsAnActiveLookupAndItsWaiter() {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val callers = Executors.newFixedThreadPool(2)
        val dns = resolver(send = { _, query, _ ->
            started.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
            dnsReply(query)
        }, maxActiveLookups = 1, maxWaitingLookups = 1, queueTimeoutMs = 6000L)

        try {
            val active = callers.submit<List<InetAddress>> { dns.lookup(host) }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val waiting = callers.submit<List<InetAddress>> { dns.lookup("queued.example") }
            assertThrows(TimeoutException::class.java) { waiting.get(100, TimeUnit.MILLISECONDS) }
            dns.close()
            for (lookup in listOf(active, waiting)) {
                val failure = assertThrows(ExecutionException::class.java) { lookup.get(2, TimeUnit.SECONDS) }
                assertTrue(failure.cause is CloudflareDns.Unavailable)
            }
            release.countDown()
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
                dnsReply(query)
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
        assertEquals(DnsDiagnostic.Phase.IDLE, disabled.diagnostic.snapshots.value.phase)
        assertEquals("127.0.0.1", disabled.dns.lookup(host).first().hostAddress)
        assertEquals(4, wireCalls.get())
        assertEquals(1, systemCalls)
    }

    @Test fun closingARouteGenerationDiscardsCachedResults() {
        var closed = false
        val dns = resolver(send = { _, q, _ -> dnsReply(q) }, closeTransport = { closed = true })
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
