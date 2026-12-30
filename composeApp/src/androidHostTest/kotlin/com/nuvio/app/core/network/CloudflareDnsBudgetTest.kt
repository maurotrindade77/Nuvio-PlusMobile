package com.nuvio.app.core.network

import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xbill.DNS.Message
import org.xbill.DNS.Type

class CloudflareDnsBudgetTest {
    @Test fun queueAndSharedWaitBothHonorTheirCallersDeadlineAndKeepTheOwnerRunning() {
        val requests = ConcurrentLinkedQueue<String>()
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val callers = Executors.newFixedThreadPool(2)
        val dns = CloudflareDns(send = { _, query, _, _ ->
            val name = Message(query).question.name.toString()
            requests.add(name)
            if (name == "holder.example.") {
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
            }
            dnsReply(query)
        }, maxActiveLookups = 1)

        try {
            val owner = callers.submit<List<InetAddress>> { dns.lookup("holder.example") }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            for (host in listOf("queued.example", "holder.example")) {
                val waiting = callers.submit<List<InetAddress>> { dns.lookup(host, dnsMonotonicMillis() + 75) }
                // Allow a scheduler margin while keeping the bound below the normal 750 ms queue.
                val failure = assertThrows(ExecutionException::class.java) { waiting.get(500, TimeUnit.MILLISECONDS) }
                assertTrue(failure.cause is CloudflareDns.Unavailable)
            }
            assertFalse(owner.isDone)
            assertEquals(listOf("holder.example.", "holder.example."), requests.toList())
            release.countDown()
            assertEquals(2, owner.get(2, TimeUnit.SECONDS).size)
            assertEquals(2, dns.lookup("queued.example").size)
            assertEquals(4, requests.size)
        } finally {
            release.countDown()
            dns.close()
            callers.shutdownNow()
        }
    }

    @Test fun revalidationDoesNotFreeAdmissionSlotsForWorkThatIsStillRunning() {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val callers = Executors.newSingleThreadExecutor()
        val dns = CloudflareDns(send = { _, query, _, _ ->
            started.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
            dnsReply(query)
        }, maxActiveLookups = 1, maxWaitingLookups = 0)
        try {
            val owner = callers.submit<List<InetAddress>> { dns.lookup("active.example") }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            dns.internetRestored()
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("active.example") }
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("other.example") }
            assertFalse(owner.isDone)
            release.countDown()
            assertEquals(2, owner.get(2, TimeUnit.SECONDS).size)
            assertEquals(2, dns.lookup("other.example").size)
        } finally {
            release.countDown()
            dns.close()
            callers.shutdownNow()
        }
    }

    @Test fun interruptingQueueAdmissionReleasesTheHostnameSlotAndKeepsTheInterrupt() {
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val callerStarted = CountDownLatch(1)
        val callers = Executors.newSingleThreadExecutor()
        val dns = CloudflareDns(send = { _, query, _, _ ->
            if (Message(query).question.name.toString() == "holder.example.") {
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
            }
            dnsReply(query)
        }, maxActiveLookups = 1, maxWaitingLookups = 1, queueTimeoutMs = 3000)
        val queued = FutureTask {
            callerStarted.countDown()
            assertThrows(CloudflareDns.Unavailable::class.java) { dns.lookup("queued.example") }
            Thread.currentThread().isInterrupted
        }
        val waiter = Thread(queued)
        try {
            val owner = callers.submit<List<InetAddress>> { dns.lookup("holder.example") }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            waiter.start()
            assertTrue(callerStarted.await(2, TimeUnit.SECONDS))
            assertThrows(TimeoutException::class.java) { queued.get(75, TimeUnit.MILLISECONDS) }
            waiter.interrupt()
            assertTrue(queued.get(2, TimeUnit.SECONDS))
            release.countDown()
            assertEquals(2, owner.get(2, TimeUnit.SECONDS).size)
            assertEquals(2, dns.lookup("queued.example").size)
        } finally {
            release.countDown()
            dns.close()
            callers.shutdownNow()
            waiter.interrupt()
            waiter.join(1000)
        }
    }

    @Test fun aPartialResultExpiresAfterFiveSecondsAndClosedGenerationsLeaveNoWorkers() {
        repeat(3) {
            val clock = AtomicLong()
            val started = CountDownLatch(2)
            val workers = ConcurrentLinkedQueue<Thread>()
            val routes = ConcurrentLinkedQueue<Int>()
            val dns = CloudflareDns(send = { route, query, _, cancellation ->
                val type = Message(query).question.type
                routes.add(route)
                if (clock.get() == 0L) {
                    started.countDown()
                    assertTrue(started.await(2, TimeUnit.SECONDS))
                    if (type == Type.AAAA) {
                        val blocked = CountDownLatch(1)
                        try { blocked.await(4, TimeUnit.SECONDS) }
                        catch (_: InterruptedException) { assertTrue(cancellation.cancelled) }
                    }
                }
                dnsReply(query, ttl = 60)
            }, now = clock::get, maxActiveLookups = 1, workerFactory = { work ->
                Thread(work).apply { isDaemon = true }.also { workers.add(it) }
            })

            try {
                assertEquals(listOf(4), dns.lookup("partial.example").map { it.address.size })
                clock.set(4_999)
                assertEquals(listOf(4), dns.lookup("partial.example").map { it.address.size })
                assertEquals(2, routes.size)
                clock.set(5_000)
                assertEquals(listOf(4, 16), dns.lookup("partial.example").map { it.address.size })
                assertEquals(listOf(0, 0, 0, 0), routes.toList())
                assertTrue(workers.size <= 3)
            } finally {
                dns.close()
                workers.forEach { it.join(1500) }
            }
            assertTrue(workers.none(Thread::isAlive))
        }
    }

    @Test fun aProbeKeepsTheWallTimeInsteadOfAddingItsParallelQueries() {
        val clock = AtomicLong()
        val entered = CountDownLatch(2)
        val dns = CloudflareDns(send = { _, query, _, _ ->
            entered.countDown()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            clock.set(120)
            dnsReply(query)
        }, now = clock::get)
        try {
            val probe = dns.probe()
            assertEquals(120, probe.elapsedMs)
            assertEquals(120, probe.a.elapsedMs)
            assertEquals(120, probe.aaaa.elapsedMs)
        } finally {
            dns.close()
        }
    }
}
