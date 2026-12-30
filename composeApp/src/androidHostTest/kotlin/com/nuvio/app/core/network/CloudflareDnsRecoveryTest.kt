package com.nuvio.app.core.network

import java.net.ConnectException
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xbill.DNS.Message
import org.xbill.DNS.Rcode

class CloudflareDnsRecoveryTest {
    private val host = "stream.example"
    private val threadPool = Executors.newFixedThreadPool(4)
    private val resolvers = ConcurrentLinkedQueue<CloudflareDns>()
    private val sessions = mutableListOf<AppDns.Session>()
    private val release = CountDownLatch(1)

    @After fun cleanUp() {
        release.countDown()
        sessions.forEach(AppDns.Session::close)
        resolvers.forEach(CloudflareDns::close)
        threadPool.shutdownNow()
    }

    private fun session(
        enabled: Boolean = true,
        now: () -> Long = ::dnsMonotonicMillis,
        mayWait: () -> Boolean = { true },
        maxActive: Int = 24,
        systemDns: Dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = error("unexpected system DNS lookup")
        },
        send: (generation: Int, route: Int, query: ByteArray, timeout: Long) -> ByteArray,
    ): AppDns.Session {
        val generations = AtomicInteger()
        return AppDns.Session(enabled, systemDns, createResolver = {
            val generation = generations.incrementAndGet()
            CloudflareDns(send = { route, query, timeout, _ -> send(generation, route, query, timeout) },
                now = now, maxActiveLookups = maxActive).also { resolvers.add(it) }
        }, now = now, mayWaitForNetwork = mayWait).also { sessions.add(it) }
    }

    private fun blocked(started: CountDownLatch) {
        started.countDown()
        assertTrue(release.await(5, TimeUnit.SECONDS))
    }

    private fun lookup(session: AppDns.Session, name: String = host): Future<List<InetAddress>> =
        threadPool.submit<List<InetAddress>> { session.dns.lookup(name) }

    private fun failure(lookup: Future<*>, timeoutMs: Long = 2500): Throwable? =
        assertThrows(ExecutionException::class.java) { lookup.get(timeoutMs, TimeUnit.MILLISECONDS) }.cause

    private fun assertNewAddresses(lookup: Future<List<InetAddress>>) {
        assertEquals(listOf(4, 16), lookup.get(2, TimeUnit.SECONDS).map { it.address.size })
        assertTrue(lookup.get().all { it.address.last() == 9.toByte() })
    }

    @Test fun replacementRecoversTheSameCallAfterLossAndAvailability() {
        val started = CountDownLatch(2)
        val waitingForNetwork = CountDownLatch(1)
        val session = session(mayWait = { waitingForNetwork.countDown(); true }) { gen, _, query, _ ->
            if (gen == 1) blocked(started)
            dnsReply(query, addressSuffix = 9)
        }
        val request = lookup(session)
        assertTrue(started.await(2, TimeUnit.SECONDS))
        session.networkChanged(available = false)
        assertTrue(waitingForNetwork.await(2, TimeUnit.SECONDS))
        session.networkChanged()
        assertNewAddresses(request)
        assertEquals(2, resolvers.size)
    }

    @Test fun lookupStartingDuringHandoffUsesOnlyTheReplacementNetwork() {
        val waiting = CountDownLatch(1)
        val clock = AtomicLong()
        val session = session(now = clock::get, mayWait = { waiting.countDown(); true }) { _, _, query, _ ->
            dnsReply(query, addressSuffix = 9)
        }
        session.networkChanged(available = false)
        clock.set(100)
        val request = lookup(session)
        assertTrue(waiting.await(2, TimeUnit.SECONDS))
        assertTrue(resolvers.isEmpty())
        clock.set(250)
        session.networkChanged()
        assertNewAddresses(request)
        assertEquals(1, resolvers.size)
    }

    @Test fun offlineRequestsDoNotExtendTheHandoffWindowOrBlockRestrictedThreads() {
        val clock = AtomicLong()
        val waits = AtomicInteger()
        val session = session(now = clock::get, mayWait = { waits.incrementAndGet(); false }) { _, _, _, _ ->
            error("No DNS calls during a network gap")
        }
        session.networkChanged(available = false)
        assertThrows(CloudflareDns.Unavailable::class.java) { session.dns.lookup(host) }
        assertEquals(1, waits.get())
        clock.set(1000)
        assertThrows(CloudflareDns.Unavailable::class.java) { session.dns.lookup(host) }
        assertEquals(1, waits.get())
        assertTrue(resolvers.isEmpty())
    }

    @Test fun lateTransportFailureCannotReinstateCooldownsAfterInternetReturns() {
        val started = CountDownLatch(2)
        val requests = AtomicInteger()
        val session = session(now = { 0L }) { _, _, query, _ ->
            if (requests.incrementAndGet() <= 8) {
                blocked(started)
                throw ConnectException()
            }
            dnsReply(query, addressSuffix = 9)
        }
        val request = lookup(session)
        assertTrue(started.await(2, TimeUnit.SECONDS))
        session.internetRestored()
        release.countDown()
        assertTrue(failure(request) is CloudflareDns.Unavailable)
        assertEquals(8, requests.get())
        assertNewAddresses(lookup(session))
        assertEquals(10, requests.get())
        assertEquals(1, resolvers.size)
    }

    @Test fun sameHostCanResolveBeforeAnOldLookupFinishesAndLateAnswersCannotReplaceIt() {
        for (oldCode in listOf(Rcode.NOERROR, Rcode.NXDOMAIN)) {
            val started = CountDownLatch(2)
            val finishOld = CountDownLatch(1)
            val requests = AtomicInteger()
            val session = session(now = { 0L }) { _, _, query, _ ->
                if (requests.incrementAndGet() <= 2) {
                    started.countDown()
                    assertTrue(finishOld.await(5, TimeUnit.SECONDS))
                    dnsReply(query, code = oldCode)
                } else dnsReply(query, addressSuffix = 9)
            }
            val old = lookup(session)
            try {
                assertTrue(started.await(2, TimeUnit.SECONDS))
                session.internetRestored()
                assertNewAddresses(lookup(session, "STREAM.example."))
                assertFalse(old.isDone)
            } finally {
                finishOld.countDown()
            }
            if (oldCode == Rcode.NOERROR) {
                assertEquals(2, old.get(2, TimeUnit.SECONDS).size)
            } else {
                assertTrue(failure(old) is CloudflareDns.LookupFailure)
            }
            assertNewAddresses(lookup(session))
            assertEquals(4, requests.get())
        }
    }

    @Test fun oldOwnerFinishingCannotDetachNewSharedWork() {
        val oldStarted = CountDownLatch(2)
        val newStarted = CountDownLatch(2)
        val requests = AtomicInteger()
        val finishOld = CountDownLatch(1)
        val session = session(now = { 0L }) { _, _, query, _ ->
            if (requests.incrementAndGet() <= 2) {
                oldStarted.countDown()
                assertTrue(finishOld.await(5, TimeUnit.SECONDS))
                dnsReply(query)
            } else {
                blocked(newStarted)
                dnsReply(query, addressSuffix = 9)
            }
        }
        val old = lookup(session)
        val current = try {
            assertTrue(oldStarted.await(2, TimeUnit.SECONDS))
            session.internetRestored()
            lookup(session).also { assertTrue(newStarted.await(2, TimeUnit.SECONDS)) }
        } finally {
            finishOld.countDown()
        }
        assertEquals(2, old.get(2, TimeUnit.SECONDS).size)
        val shared = lookup(session)
        assertThrows(TimeoutException::class.java) { shared.get(75, TimeUnit.MILLISECONDS) }
        release.countDown()
        assertNewAddresses(current)
        assertNewAddresses(shared)
        assertEquals(4, requests.get())
    }

    @Test fun lossWithoutAReplacementWaitsAtMostOneSecond() {
        val started = CountDownLatch(2)
        val waitingForNetwork = CountDownLatch(1)
        val session = session(mayWait = { waitingForNetwork.countDown(); true }) { _, _, query, _ ->
            blocked(started)
            dnsReply(query)
        }
        val request = lookup(session)
        assertTrue(started.await(2, TimeUnit.SECONDS))
        session.networkChanged(available = false)
        assertTrue(waitingForNetwork.await(2, TimeUnit.SECONDS))
        assertThrows(TimeoutException::class.java) { request.get(50, TimeUnit.MILLISECONDS) }
        assertTrue(failure(request, 1750) is CloudflareDns.Unavailable)
        assertEquals(1, resolvers.size)
        assertEquals(listOf(4, 16), session.dns.lookup("localhost.").map { it.address.size })
    }

    @Test fun recoveryOnlyUsesTheRemainderOfTheOriginalBudget() {
        val clock = AtomicLong()
        val admissionStarted = CountDownLatch(2)
        val releaseAdmission = CountDownLatch(1)
        val started = CountDownLatch(2)
        val waitingForNetwork = CountDownLatch(1)
        val retryStarted = CountDownLatch(2)
        val retries = ConcurrentLinkedQueue<Long>()
        val session = session(now = clock::get, mayWait = { waitingForNetwork.countDown(); true }, maxActive = 1) { gen, _, query, timeout ->
            if (gen == 1 && Message(query).question.name.toString() == "admission.example.") {
                admissionStarted.countDown()
                assertTrue(releaseAdmission.await(3, TimeUnit.SECONDS))
            } else if (gen == 1) blocked(started) else {
                retries.add(timeout)
                retryStarted.countDown()
                assertTrue(retryStarted.await(2, TimeUnit.SECONDS))
                clock.set(8000)
            }
            dnsReply(query, addressSuffix = 9)
        }
        val admission = lookup(session, "admission.example")
        assertTrue(admissionStarted.await(2, TimeUnit.SECONDS))
        val request = lookup(session)
        assertThrows(TimeoutException::class.java) { request.get(75, TimeUnit.MILLISECONDS) }
        clock.set(500)
        releaseAdmission.countDown()
        assertNewAddresses(admission)
        assertTrue(started.await(2, TimeUnit.SECONDS))
        clock.set(7500)
        session.networkChanged(available = false)
        assertTrue(waitingForNetwork.await(2, TimeUnit.SECONDS))
        clock.set(7750)
        session.networkChanged()
        assertTrue(failure(request) is CloudflareDns.Unavailable)
        assertEquals(listOf(250L, 250L), retries.toList())
        assertEquals(2, resolvers.size)
    }

    @Test fun aReplacementAtTheDeadlineCannotStartAnotherLookup() {
        val clock = AtomicLong()
        val started = CountDownLatch(2)
        val waiting = CountDownLatch(1)
        val session = session(now = clock::get, mayWait = { waiting.countDown(); true }) { _, _, query, _ ->
            blocked(started)
            dnsReply(query)
        }
        val request = lookup(session)
        assertTrue(started.await(2, TimeUnit.SECONDS))
        clock.set(7600)
        session.networkChanged(available = false)
        assertTrue(waiting.await(2, TimeUnit.SECONDS))
        clock.set(8000)
        session.networkChanged()
        assertTrue(failure(request) is CloudflareDns.Unavailable)
        assertEquals(1, resolvers.size)
    }

    @Test fun aSecondNetworkChangeDoesNotStartAThirdLookup() {
        val first = CountDownLatch(2)
        val second = CountDownLatch(2)
        val session = session { gen, _, query, _ ->
            blocked(if (gen == 1) first else second)
            dnsReply(query)
        }
        val request = lookup(session)
        assertTrue(first.await(2, TimeUnit.SECONDS))
        session.networkChanged()
        assertTrue(second.await(2, TimeUnit.SECONDS))
        session.networkChanged()
        assertTrue(failure(request) is CloudflareDns.GenerationClosed)
        assertEquals(2, resolvers.size)
    }

    @Test fun failureEmptyAndNxDomainOnTheSameGenerationAreNotRetried() {
        val routes = AtomicInteger()
        val session = session { _, _, query, _ ->
            routes.incrementAndGet()
            when (Message(query).question.name.toString()) {
                "failure.example." -> throw ConnectException()
                "missing.example." -> dnsReply(query, code = Rcode.NXDOMAIN)
                else -> dnsReply(query, empty = true)
            }
        }
        // Check authoritative replies before the transport failure starts route cooldowns.
        for (domain in listOf("missing.example", "empty.example", "failure.example")) {
            assertThrows(CloudflareDns.LookupFailure::class.java) { session.dns.lookup(domain) }
        }
        assertThrows(CloudflareDns.InvalidHost::class.java) { session.dns.lookup("") }
        assertEquals(12, routes.get())
        assertEquals(1, resolvers.size)
    }

    @Test fun activeQueuedAndSharedLookupsRecoverAndIgnoreLateOldAnswers() {
        for (oldCode in listOf(Rcode.NOERROR, Rcode.NXDOMAIN)) {
            val active = CountDownLatch(2)
            val releaseOld = CountDownLatch(1)
            val oldCompleted = CountDownLatch(2)
            val newDomains = ConcurrentLinkedQueue<String>()
            val session = session(maxActive = 1) { gen, _, query, _ ->
                if (gen == 1) {
                    active.countDown()
                    var released = false
                    while (!released) {
                        try {
                            released = releaseOld.await(5, TimeUnit.SECONDS)
                            assertTrue(released)
                        } catch (_: InterruptedException) {
                            // Imitate a transport which delivers a reply after cancellation.
                        }
                    }
                    oldCompleted.countDown()
                    dnsReply(query, code = oldCode)
                } else {
                    newDomains.add(Message(query).question.name.toString().lowercase())
                    dnsReply(query, addressSuffix = 9)
                }
            }
            try {
                val first = lookup(session)
                assertTrue(active.await(2, TimeUnit.SECONDS))
                val shared = lookup(session, "STREAM.example.")
                val queued = lookup(session, "queued.example")
                assertThrows(TimeoutException::class.java) { shared.get(75, TimeUnit.MILLISECONDS) }
                assertThrows(TimeoutException::class.java) { queued.get(75, TimeUnit.MILLISECONDS) }
                session.networkChanged()
                listOf(first, shared, queued).forEach(::assertNewAddresses)
                releaseOld.countDown()
                assertTrue(oldCompleted.await(2, TimeUnit.SECONDS))
                assertNewAddresses(lookup(session))
                assertEquals(mapOf("$host." to 2, "queued.example." to 2), newDomains.groupingBy { it }.eachCount())
            } finally {
                releaseOld.countDown()
            }
        }
    }

    @Test fun interruptingNetworkWaitPreservesInterruptAndPreventsRecovery() {
        val started = CountDownLatch(2)
        val waiting = CountDownLatch(1)
        val interruptPreserved = CountDownLatch(1)
        val session = session(mayWait = { waiting.countDown(); true }) { _, _, query, _ ->
            blocked(started)
            dnsReply(query)
        }
        val caller = Thread {
            try {
                session.dns.lookup(host)
            } catch (_: CloudflareDns.LookupFailure) {
                if (Thread.currentThread().isInterrupted) interruptPreserved.countDown()
            }
        }
        caller.start()
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            session.networkChanged(available = false)
            assertTrue(waiting.await(2, TimeUnit.SECONDS))
            caller.interrupt()
            assertTrue(interruptPreserved.await(2, TimeUnit.SECONDS))
            session.networkChanged()
            assertEquals(1, resolvers.size)
        } finally {
            caller.interrupt()
            caller.join(1000)
        }
    }

    @Test fun defaultModeOnlyUsesDoHAfterAnExplicitDiagnostic() {
        val normal = listOf(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1)))
        val systemCalls = AtomicInteger()
        val probeStarted = CountDownLatch(2)
        val session = session(enabled = false, systemDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                systemCalls.incrementAndGet()
                return normal
            }
        }) { _, _, query, _ ->
            blocked(probeStarted)
            dnsReply(query)
        }
        assertEquals(normal, session.dns.lookup(host))
        assertEquals(0, resolvers.size)
        session.test()
        assertTrue(probeStarted.await(2, TimeUnit.SECONDS))
        assertFalse(session.cloudflareEnabled)
        assertEquals(normal, session.dns.lookup(host))
        assertEquals(2, systemCalls.get())
        session.networkChanged(available = false)
        assertEquals(DnsDiagnostic.Phase.NETWORK_CHANGED, session.diagnostic.snapshots.value.phase)
        assertEquals(1, resolvers.size)
    }
}
