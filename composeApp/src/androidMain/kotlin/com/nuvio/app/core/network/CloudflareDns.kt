package com.nuvio.app.core.network

// Adapted from Nuvio Native Legacy by Mauro Trindade (GPL-3.0).
// https://github.com/maurotrindade77/nuvio-plus/tree/8425838a2331fac9e5008087f24946d2f23cd23e/docs/features/dns-cloudflare

import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.LinkedHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xbill.DNS.AAAARecord
import org.xbill.DNS.ARecord
import org.xbill.DNS.Address
import org.xbill.DNS.CNAMERecord
import org.xbill.DNS.DClass
import org.xbill.DNS.Flags
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Opcode
import org.xbill.DNS.Rcode
import org.xbill.DNS.Record
import org.xbill.DNS.SOARecord
import org.xbill.DNS.Section
import org.xbill.DNS.Type

internal class CloudflareDns(
    private val send: (Int, ByteArray, Long) -> ByteArray,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val closeTransport: () -> Unit = {},
    private val maxActiveLookups: Int = 24,
    private val maxWaitingLookups: Int = 24,
    private val queueTimeoutMs: Long = 750L,
) : Dns {
    internal sealed class LookupFailure(message: String) : UnknownHostException(message)
    internal class Unavailable : LookupFailure("Cloudflare DNS (DoH) unavailable")
    private class InvalidHost : LookupFailure("Cloudflare DNS: no address for hostname")
    private class InvalidAnswer : IOException()
    enum class QueryStatus { ADDRESSES, NO_ADDRESSES, TIMEOUT, NO_RESPONSE }
    data class QueryReport(
        val status: QueryStatus = QueryStatus.NO_RESPONSE,
        val route: Int? = null,
        val elapsedMs: Int = 0,
    )
    data class Probe(val a: QueryReport = QueryReport(), val aaaa: QueryReport = QueryReport(), val elapsedMs: Int = 0)
    private data class Answer(
        val addresses: List<InetAddress>,
        val expires: Long,
        val nxDomain: Boolean = false,
    )
    private data class Cached(val answer: Answer?, val expires: Long)
    private data class QueryResult(val report: QueryReport, val answer: Answer? = null)
    private val lock = ReentrantLock(true)
    private val slotAvailable = lock.newCondition()
    private val cache = LinkedHashMap<Name, Cached>(64, 0.75f, true)
    private val flights = HashMap<Name, FutureTask<Answer>>()
    private val cooldowns = Array(FAMILIES.size) { newCooldown() }
    private var activeLookups = 0
    @Volatile private var closed = false

    // Bound network workers separately from admitted hostnames. The queue
    // accommodates both families for each admitted hostname and a diagnostic.
    private val workers = (maxActiveLookups + FAMILIES.size).let { count ->
        ThreadPoolExecutor(count, count, 15, TimeUnit.SECONDS, ArrayBlockingQueue((maxActiveLookups + 1) * FAMILIES.size)) { task ->
            Thread(task, "nuvio-doh").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }
    }

    fun close() {
        lock.withLock {
            if (closed) return
            closed = true
            cache.clear()
            flights.values.forEach { it.cancel(false) }
            slotAvailable.signalAll()
        }
        workers.shutdownNow().forEach { (it as? FutureTask<*>)?.cancel(false) }
        closeTransport()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        if (closed) throw Unavailable()
        val host = hostname.trimEnd('.').removeSurrounding("[", "]")
        val literal = Address.toByteArray(host, Address.IPv4) ?: Address.toByteArray(host, Address.IPv6)
        if (literal != null) return listOf(InetAddress.getByAddress(literal))
        if (host.equals("localhost", true) || host.endsWith(".localhost", true)) return listOf(
            InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
            InetAddress.getByAddress(ByteArray(16).also { it[15] = 1 }),
        )
        val name = try { Name.fromString(host, Name.root) }
        catch (_: IOException) { throw InvalidHost() }
        return resolve(name).addresses.ifEmpty { throw InvalidHost() }
    }

    private fun resolve(name: Name): Answer {
        var owner = false
        val task = lock.withLock {
            if (closed) throw Unavailable()
            cache[name]?.let {
                if (it.expires > now()) return it.answer ?: throw Unavailable()
                cache.remove(name)
            }
            flights[name] ?: run {
                if (flights.size >= maxActiveLookups + maxWaitingLookups) throw Unavailable()
                owner = true
                FutureTask { runLookup(name) }.also { flights[name] = it }
            }
        }
        try {
            if (owner) task.run()
            val answer = task.get()
            if (closed) throw Unavailable()
            return answer
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw Unavailable()
        } catch (_: CancellationException) {
            throw Unavailable()
        } catch (e: ExecutionException) {
            if (owner && e.cause is InterruptedException) Thread.currentThread().interrupt()
            throw (e.cause as? UnknownHostException ?: Unavailable())
        } finally {
            if (owner) lock.withLock { flights.remove(name) }
        }
    }

    private fun runLookup(name: Name): Answer {
        lock.withLock {
            var remaining = TimeUnit.MILLISECONDS.toNanos(queueTimeoutMs)
            while (!closed && activeLookups >= maxActiveLookups) {
                if (remaining <= 0) throw Unavailable()
                remaining = slotAvailable.awaitNanos(remaining)
            }
            if (closed) throw Unavailable()
            activeLookups++
        }
        try {
            val answer = queryBoth(name)
            remember(name, answer, answer.expires)
            return answer
        } catch (e: Unavailable) {
            if (!Thread.currentThread().isInterrupted) remember(name, null, now() + FAILURE_MS)
            throw e
        } finally {
            lock.withLock {
                activeLookups--
                slotAvailable.signal()
            }
        }
    }

    private fun remember(name: Name, answer: Answer?, expires: Long) = lock.withLock {
        if (closed || expires <= now()) return@withLock
        cache[name] = Cached(answer, expires)
        if (cache.size > MAX_CACHE) cache.remove(cache.keys.first())
    }

    private fun queryBoth(name: Name): Answer {
        val (ipv4, ipv6) = queryFamilies(name, now(), allowPartial = true)
        val a = ipv4?.answer
        val aaaa = ipv6?.answer
        val addresses = (a?.addresses.orEmpty() + aaaa?.addresses.orEmpty()).distinct()
        if (addresses.isEmpty()) {
            if (a?.nxDomain == true) return a
            if (aaaa?.nxDomain == true) return aaaa
            if (a == null || aaaa == null) throw Unavailable()
        }
        val partialExpiry = now() + PARTIAL_MS
        return Answer(addresses, minOf(a?.expires ?: partialExpiry, aaaa?.expires ?: partialExpiry))
    }

    fun probe(): Probe {
        val name = Name.fromString(PROBE_HOST, Name.root)
        val start = now()
        // Use the app's live DoH clients and the same wire validation. Each
        // user-initiated test has its own route cooldown and no cached answer.
        val (a, aaaa) = queryFamilies(name, start, allowPartial = false)
        val elapsed = elapsedSince(start)
        val timedOut = QueryReport(QueryStatus.TIMEOUT, elapsedMs = elapsed)
        return Probe(a?.report ?: timedOut, aaaa?.report ?: timedOut, elapsed)
    }

    private fun queryFamilies(name: Name, start: Long, allowPartial: Boolean): Array<QueryResult?> {
        val deadline = start + TOTAL_MS
        var waitUntil = deadline
        val results = arrayOfNulls<QueryResult>(FAMILIES.size)
        val completed = LinkedBlockingQueue<FutureTask<IndexedValue<QueryResult>>>()
        val tasks = FAMILIES.mapIndexed { index, type ->
            val routeCooldown = if (allowPartial) cooldowns[index] else newCooldown()
            object : FutureTask<IndexedValue<QueryResult>>(Callable {
                IndexedValue(index, query(name, type, deadline, routeCooldown))
            }) {
                override fun done() { completed.add(this) }
            }
        }
        try {
            tasks.forEach { workers.execute(it) }
            repeat(tasks.size) {
                val task = completed.poll((waitUntil - now()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                    ?: return results
                val (index, result) = task.get()
                results[index] = result
                if (allowPartial && result.report.status == QueryStatus.ADDRESSES) {
                    waitUntil = minOf(waitUntil, now() + FAMILY_GRACE_MS)
                }
            }
            return results
        } catch (_: RejectedExecutionException) {
            throw Unavailable()
        } catch (_: CancellationException) {
            throw Unavailable()
        } finally {
            tasks.forEach {
                it.cancel(true)
                workers.remove(it)
            }
        }
    }

    private fun query(name: Name, type: Int, deadline: Long, routeCooldown: LongArray): QueryResult {
        val start = now()
        val request = Message.newQuery(Record.newRecord(name, type, DClass.IN))
        val wire = request.toWire()
        var timedOut = false
        for (endpoint in ENDPOINTS.indices) {
            val remaining = deadline - now()
            if (closed || Thread.currentThread().isInterrupted) break
            if (remaining <= 0) {
                timedOut = true
                break
            }
            if (lock.withLock { routeCooldown[endpoint] > now() }) continue
            val bytes = try { send(endpoint, wire, minOf(remaining, ATTEMPT_MS)) }
            catch (error: IOException) {
                if (closed || Thread.currentThread().isInterrupted) break
                if (error is InterruptedIOException) timedOut = true
                lock.withLock { routeCooldown[endpoint] = now() + COOLDOWN_MS }
                continue
            }
            try {
                val answer = decode(request, bytes)
                val status = if (answer.addresses.isEmpty()) QueryStatus.NO_ADDRESSES else QueryStatus.ADDRESSES
                return QueryResult(QueryReport(status, endpoint, elapsedSince(start)), answer)
            }
            catch (_: IOException) { /* Try another Cloudflare route. */ }
        }
        val status = if (timedOut) QueryStatus.TIMEOUT else QueryStatus.NO_RESPONSE
        return QueryResult(QueryReport(status, elapsedMs = elapsedSince(start)))
    }

    private fun elapsedSince(start: Long): Int = (now() - start).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    private fun decode(request: Message, wire: ByteArray): Answer {
        val msg = Message(wire)
        val head = msg.header
        val question = request.question
        if (head.id != request.header.id || !head.getFlag(Flags.QR.toInt()) ||
            head.opcode != Opcode.QUERY || head.getFlag(Flags.TC.toInt()) ||
            msg.getSection(Section.QUESTION).size != 1 || msg.question != question) throw InvalidAnswer()
        if (msg.rcode != Rcode.NOERROR && msg.rcode != Rcode.NXDOMAIN) throw InvalidAnswer()
        val received = now()
        val records = msg.getSection(Section.ANSWER).filter { it.dClass == DClass.IN }
        val visited = HashSet<Name>()
        var canonical = question.name
        var ttl = MAX_TTL
        while (visited.add(canonical) && visited.size <= MAX_ALIASES) {
            val aliases = records.filterIsInstance<CNAMERecord>().filter { it.name == canonical }
            if (aliases.isEmpty()) {
                val rr = records.filter { it.name == canonical && it.type == question.type }
                if (rr.isNotEmpty() && msg.rcode == Rcode.NOERROR) return Answer(rr.map {
                    when (it) {
                        is ARecord -> it.address
                        is AAAARecord -> it.address
                        else -> throw InvalidAnswer()
                    }
                }.distinct(), received + 1000 * minOf(ttl, rr.minOf { it.ttl }))
                val negative = msg.getSection(Section.AUTHORITY).filterIsInstance<SOARecord>()
                    .filter { it.dClass == DClass.IN && canonical.subdomain(it.name) }
                    .minOfOrNull { minOf(it.ttl, it.minimum) } ?: 0
                return Answer(emptyList(), received + 1000 * minOf(ttl, negative, NEGATIVE_TTL), msg.rcode == Rcode.NXDOMAIN)
            }
            val next = aliases.first().target
            if (aliases.any { it.target != next }) throw InvalidAnswer()
            ttl = minOf(ttl, aliases.minOf { it.ttl })
            canonical = next
        }
        throw InvalidAnswer()
    }

    companion object {
        private const val HOST = "cloudflare-dns.com"
        internal const val PROBE_HOST = "example.com"
        private const val ENDPOINT = "https://cloudflare-dns.com/dns-query"
        internal val ENDPOINTS = listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001")
        private const val ATTEMPT_MS = 1000L
        private const val TOTAL_MS = 8000L
        private const val FAMILY_GRACE_MS = 300L
        private const val COOLDOWN_MS = 15_000L
        private const val MAX_TTL = 300L
        private const val NEGATIVE_TTL = 60L
        private const val PARTIAL_MS = 5000L
        private const val FAILURE_MS = 5000L
        private const val MAX_CACHE = 256
        private const val MAX_ALIASES = 16
        private const val MAX_WIRE = 65_535L
        private val DNS_WIRE = "application/dns-message".toMediaType()
        private val FAMILIES = intArrayOf(Type.A, Type.AAAA)

        private fun newCooldown() = LongArray(ENDPOINTS.size) { Long.MIN_VALUE }

        fun create(): CloudflareDns {
            val clients = ENDPOINTS.map { address ->
                val bytes = Address.toByteArray(address, if (':' in address) Address.IPv6 else Address.IPv4)
                val pinned = InetAddress.getByAddress(bytes)
                OkHttpClient.Builder().proxy(Proxy.NO_PROXY).retryOnConnectionFailure(false)
                    .followRedirects(false).followSslRedirects(false)
                    .dns(object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> =
                            if (hostname == HOST) listOf(pinned) else throw Unavailable()
                    })
                    .build()
            }
            return CloudflareDns(send = { endpoint, wire, timeout ->
                val request = Request.Builder().url(ENDPOINT)
                    .header("Accept", DNS_WIRE.toString()).post(wire.toRequestBody(DNS_WIRE)).build()
                val call = clients[endpoint].newCall(request)
                call.timeout().timeout(timeout, TimeUnit.MILLISECONDS)
                call.execute().use { response ->
                    val body = response.body
                    if (!response.isSuccessful || body.contentType()?.let { it.type == "application" && it.subtype == "dns-message" } != true)
                        throw IOException("Invalid DoH HTTP response")
                    val source = body.source()
                    if (source.request(MAX_WIRE + 1)) throw IOException("DoH response too large")
                    source.readByteArray()
                }
            }, closeTransport = {
                clients.forEach {
                    it.dispatcher.cancelAll()
                    it.connectionPool.evictAll()
                }
            })
        }
    }
}
