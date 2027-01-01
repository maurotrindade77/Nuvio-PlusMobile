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
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import okhttp3.Call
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

internal fun dnsMonotonicMillis(): Long = System.nanoTime() / 1_000_000

/** Only populated between an OkHttp dnsStart and the matching lookup on its thread. */
internal object LookupEvidence {
    private val observer = ThreadLocal<((String) -> Unit)?>()
    fun begin(report: (String) -> Unit) = observer.set(report)
    fun end() = observer.remove()
    fun mark(kind: String) = observer.get()?.invoke(kind)
}

internal class CloudflareDns(
    private val send: (Int, ByteArray, Long, QueryCancellation) -> ByteArray,
    private val now: () -> Long = ::dnsMonotonicMillis,
    private val closeTransport: () -> Unit = {},
    private val maxActiveLookups: Int = 24,
    private val maxWaitingLookups: Int = 24,
    private val queueTimeoutMs: Long = 750L,
    workerFactory: ThreadFactory = ThreadFactory { task -> Thread(task, "nuvio-doh").apply { isDaemon = true } },
) : Dns {
    internal sealed class LookupFailure(message: String) : UnknownHostException(message)
    internal open class Unavailable : LookupFailure("Cloudflare DNS (DoH) unavailable")
    internal class GenerationClosed : Unavailable()
    internal class InvalidHost : LookupFailure("Cloudflare DNS: invalid hostname")
    private class NoAddress : LookupFailure("Cloudflare DNS: no address for hostname")
    private class InvalidAnswer : IOException()
    enum class QueryStatus(val validReply: Boolean) {
        ADDRESSES(true), NO_ADDRESSES(true), TIMEOUT(false), NO_RESPONSE(false),
    }
    data class QueryReport(
        val status: QueryStatus = QueryStatus.NO_RESPONSE,
        val route: Int? = null,
        val elapsedMs: Int = 0,
        val addresses: List<String> = emptyList(),
    )
    data class Probe(val a: QueryReport = QueryReport(), val aaaa: QueryReport = QueryReport(), val elapsedMs: Int = 0)
    private data class Answer(
        val addresses: List<InetAddress>,
        val expires: Long,
        val nxDomain: Boolean = false,
    )
    private class Cached(
        val answer: Answer?,
        val expires: Long,
        val waitingForFamily: Int? = null,
    ) {
        constructor(answer: Answer) : this(answer, answer.expires)
    }

    private data class QueryResult(
        val report: QueryReport,
        val answer: Answer? = null,
        val receivedPayload: Boolean = answer != null,
    )

    // Queries for distinct names can use the same DoH endpoint concurrently.
    // Order outcomes by start sequence under the resolver lock. Late failures
    // must not hide a newly working route, or vice versa.
    private class Route {
        var started = 0L
        private var completed = 0L
        var until = Long.MIN_VALUE
            private set

        fun complete(attempt: Long, unavailableUntil: Long) {
            if (attempt <= completed) return
            completed = attempt
            until = unavailableUntil
        }
    }

    private val lock = ReentrantLock(true)
    private val slotAvailable = lock.newCondition()
    private val cache = LinkedHashMap<Name, Cached>(64, 0.75f, true)
    private inner class Flight(val name: Name, val deadline: Long) {
        var started = false
        val task = FutureTask<Answer> { runLookup(this) }
    }
    // New callers join only current work. Detached lookups still count toward
    // admission limits and must be cancelled if the entire network goes away.
    private val flights = HashMap<Name, Flight>()
    private val admitted = HashSet<Flight>()
    private val pendingQueries = mutableMapOf<QueryCancellation, FutureTask<*>>()
    private var cooldowns = newCooldowns()
    private var activeLookups = 0
    @Volatile private var closed = false

    // Bound network workers separately from admitted hostnames. The queue
    // accommodates both families for each admitted hostname and a diagnostic.
    private val workers = (maxActiveLookups + FAMILIES.size).let { count ->
        ThreadPoolExecutor(
            count, count, 15, TimeUnit.SECONDS,
            ArrayBlockingQueue((maxActiveLookups + 1) * FAMILIES.size), workerFactory,
        ).apply { allowCoreThreadTimeOut(true) }
    }

    /** A family owns at most one active HTTP call at a time. */
    internal class QueryCancellation {
        var ageSeconds = 0L
        @Volatile var cancelled = false
            private set
        private var call: Call? = null

        @Synchronized
        fun attach(call: Call) {
            if (cancelled) throw IOException("DNS query cancelled")
            this.call = call
        }

        @Synchronized
        fun detach() {
            call = null
        }

        fun cancel() {
            val active = synchronized(this) {
                cancelled = true
                call.also { call = null }
            }
            active?.cancel()
        }
    }

    /** Android revalidated the same network. Keep DNS answers, including authoritative negatives. */
    fun internetRestored() {
        lock.withLock {
            if (closed) return
            // Give subsequent lookups a fresh set so a late timeout from the outage
            // cannot suppress a route on the working connection.
            cooldowns = newCooldowns()
            // A player resuming now must not wait on the old, possibly stalled
            // socket for this same host. Queued lookups haven't sent anything yet.
            flights.values.removeAll { it.started }
            cache.values.removeAll { it.answer == null }
        }
    }

    fun close() {
        val queries = lock.withLock {
            if (closed) return
            closed = true
            cache.clear()
            admitted.forEach { it.task.cancel(false) }
            slotAvailable.signalAll()
            pendingQueries.toMap().also { pendingQueries.clear() }
        }
        queries.forEach { (cancellation, task) ->
            cancellation.cancel()
            task.cancel(true)
        }
        workers.shutdownNow().forEach { (it as? FutureTask<*>)?.cancel(false) }
        closeTransport()
    }

    override fun lookup(hostname: String): List<InetAddress> = lookup(hostname, now() + TOTAL_MS)

    fun lookup(hostname: String, deadline: Long): List<InetAddress> {
        checkOpen()
        localAddresses(hostname)?.let { return it }
        val host = hostname.trimEnd('.')
        val name = try { Name.fromString(host, Name.root) }
        catch (_: IOException) { throw InvalidHost() }
        if (host.isEmpty()) throw InvalidHost()
        val answer = resolve(name, deadline)
        LookupEvidence.mark("DoH")
        return answer.addresses.ifEmpty { throw NoAddress() }
    }

    private fun checkOpen() {
        if (closed) throw GenerationClosed()
    }

    private fun remaining(deadline: Long): Long {
        checkOpen()
        if (Thread.currentThread().isInterrupted) throw Unavailable()
        return (deadline - now()).takeIf { it > 0 } ?: throw Unavailable()
    }

    private fun resolve(name: Name, deadline: Long): Answer {
        var owner = false
        val flight = lock.withLock {
            remaining(deadline)
            val time = now()
            cache[name]?.let { cached ->
                val family = cached.waitingForFamily
                if (cached.expires > time && (family == null || cooldowns[family].all { it.until > time })) {
                    LookupEvidence.mark("cache")
                    return cached.answer ?: throw Unavailable()
                }
                cache.remove(name)
            }
            flights[name] ?: run {
                // During an outage, use cached answers and join existing lookups
                // first. Do not enqueue two workers if neither family can send.
                if (cooldowns.all { routes -> routes.all { it.until > time } }) throw Unavailable()
                if (admitted.size >= maxActiveLookups + maxWaitingLookups) throw Unavailable()
                owner = true
                Flight(name, deadline).also {
                    admitted.add(it)
                    flights[name] = it
                }
            }
        }
        try {
            val task = flight.task
            if (owner) task.run()
            val answer = task.get(remaining(deadline), TimeUnit.MILLISECONDS)
            remaining(deadline)
            return answer
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw Unavailable()
        } catch (_: CancellationException) {
            checkOpen()
            throw Unavailable()
        } catch (_: TimeoutException) {
            checkOpen()
            throw Unavailable()
        } catch (e: ExecutionException) {
            if (owner && e.cause is InterruptedException) Thread.currentThread().interrupt()
            checkOpen()
            throw (e.cause as? UnknownHostException ?: Unavailable())
        } finally {
            if (owner) lock.withLock {
                admitted.remove(flight)
                if (flights[name] === flight) flights.remove(name)
            }
        }
    }

    private fun runLookup(flight: Flight): Answer {
        val name = flight.name
        val deadline = flight.deadline
        val routes = lock.withLock {
            val waitMs = minOf(queueTimeoutMs, remaining(deadline))
            val queueDeadline = now() + waitMs
            var waitNanos = TimeUnit.MILLISECONDS.toNanos(waitMs)
            var waited = false
            while (!closed && activeLookups >= maxActiveLookups) {
                waitNanos = minOf(waitNanos, TimeUnit.MILLISECONDS.toNanos(minOf(deadline, queueDeadline) - now()))
                if (waitNanos <= 0) throw Unavailable()
                waited = true
                waitNanos = slotAvailable.awaitNanos(waitNanos)
            }
            if (waited && !closed && (waitNanos <= 0 || now() >= queueDeadline)) {
                slotAvailable.signal()
                throw Unavailable()
            }
            remaining(deadline)
            flight.started = true
            activeLookups++
            cooldowns
        }
        try {
            val result = queryBoth(name, deadline, routes)
            remaining(deadline)
            remember(name, result, routes)
            return result.answer ?: throw Unavailable()
        } finally {
            lock.withLock {
                activeLookups--
                slotAvailable.signal()
            }
        }
    }

    private fun remember(name: Name, result: Cached, routes: Array<Array<Route>>) = lock.withLock {
        // Never let a late address or NXDOMAIN overwrite a post-recovery answer.
        if (closed || result.expires <= now() || routes !== cooldowns) return@withLock
        cache[name] = result
        if (cache.size > MAX_CACHE) cache.remove(cache.keys.first())
    }

    private fun queryBoth(name: Name, deadline: Long, routes: Array<Array<Route>>): Cached {
        val results = queryFamilies(name, deadline, routes, allowPartial = true)
        val (ipv4, ipv6) = results
        val a = ipv4?.answer
        val aaaa = ipv6?.answer
        val addresses = (a?.addresses.orEmpty() + aaaa?.addresses.orEmpty()).distinct()
        if (addresses.isEmpty()) {
            val negative = a?.takeIf { it.nxDomain } ?: aaaa?.takeIf { it.nxDomain }
            if (negative != null) {
                // An address received within the grace period wins above. If the
                // other worker was still pending, keep only a short partial result.
                val expires = if (ipv4 == null || ipv6 == null) {
                    minOf(negative.expires, now() + PARTIAL_MS)
                } else negative.expires
                return Cached(negative, expires)
            }
            if (a == null || aaaa == null) {
                // With an unfinished family, the deadline or worker queue may have
                // prevented a lookup. Only cache a failure after both complete.
                if (ipv4 == null || ipv6 == null) throw Unavailable()
                // Route cooldowns already cover transport failures. Keeping
                // another per-name timer would mask a newly recovered route
                // and evict healthy cache entries during a request burst.
                if (!ipv4.receivedPayload && !ipv6.receivedPayload) throw Unavailable()
                // NODATA covers just one family. Suppress repeated queries while
                // the other has no route, but allow it again as soon as a route
                // recovers, including via a concurrent lookup. A DNS server
                // failure (e.g. SERVFAIL) retains its ordinary short backoff.
                val missing = if (a != null || aaaa != null) {
                    results.indexOfFirst { it?.receivedPayload == false }.takeIf { it >= 0 }
                } else null
                return Cached(null, now() + FAILURE_MS, missing)
            }
        }
        val partialExpiry = now() + PARTIAL_MS
        return Cached(Answer(addresses, minOf(a?.expires ?: partialExpiry, aaaa?.expires ?: partialExpiry)))
    }

    fun probe(start: Long = now()): Probe {
        val name = Name.fromString(PROBE_HOST, Name.root)
        // Use the app's live DoH clients and the same wire validation. Each
        // user-initiated test has its own route cooldown and no cached answer.
        val (a, aaaa) = queryFamilies(name, start + TOTAL_MS, newCooldowns(), allowPartial = false)
        val elapsed = elapsedSince(start)
        val timedOut = QueryReport(QueryStatus.TIMEOUT, elapsedMs = elapsed)
        fun report(result: QueryResult?): QueryReport = result?.let {
            it.report.copy(addresses = it.answer?.addresses.orEmpty().mapNotNull(InetAddress::getHostAddress))
        } ?: timedOut
        return Probe(report(a), report(aaaa), elapsed)
    }

    private fun queryFamilies(
        name: Name, deadline: Long, routes: Array<Array<Route>>, allowPartial: Boolean,
    ): Array<QueryResult?> {
        var waitUntil = deadline
        val results = arrayOfNulls<QueryResult>(FAMILIES.size)
        val completed = LinkedBlockingQueue<FutureTask<IndexedValue<QueryResult>>>()
        val cancellations = Array(FAMILIES.size) { QueryCancellation() }
        val tasks = FAMILIES.mapIndexed { index, type ->
            val routeCooldown = routes[index]
            object : FutureTask<IndexedValue<QueryResult>>(Callable {
                IndexedValue(index, query(name, type, deadline, routeCooldown, cancellations[index]))
            }) {
                override fun done() { completed.add(this) }
            }
        }
        lock.withLock {
            remaining(deadline)
            tasks.forEachIndexed { index, task -> pendingQueries[cancellations[index]] = task }
        }
        try {
            tasks.forEach { workers.execute(it) }
            repeat(tasks.size) {
                val task = completed.poll((waitUntil - now()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                    ?: return results
                val (index, result) = task.get()
                results[index] = result
                // RFC 2308: NXDOMAIN covers the name across record types.
                // Only a cacheable negative with a matching SOA may shorten
                // the wait. NODATA is specific to this family. Probes need both.
                if (allowPartial) {
                    val graceEnd = now() + FAMILY_GRACE_MS
                    val negative = result.answer?.let { it.nxDomain && it.expires > graceEnd } == true
                    if (result.report.status == QueryStatus.ADDRESSES || negative) {
                        waitUntil = minOf(waitUntil, graceEnd)
                    }
                }
            }
            return results
        } catch (_: RejectedExecutionException) {
            checkOpen()
            throw Unavailable()
        } catch (_: CancellationException) {
            checkOpen()
            throw Unavailable()
        } finally {
            cancellations.forEach(QueryCancellation::cancel)
            tasks.forEach {
                it.cancel(true)
                workers.remove(it)
            }
            lock.withLock { cancellations.forEach(pendingQueries::remove) }
        }
    }

    private fun query(
        name: Name,
        type: Int,
        deadline: Long,
        routeCooldown: Array<Route>,
        cancellation: QueryCancellation,
    ): QueryResult {
        val start = now()
        val request = Message.newQuery(Record.newRecord(name, type, DClass.IN))
        val wire = request.toWire()
        var timedOut = false
        var receivedPayload = false
        for (endpoint in ENDPOINTS.indices) {
            val remaining = deadline - now()
            if (closed || cancellation.cancelled || Thread.currentThread().isInterrupted) break
            if (remaining <= 0) {
                timedOut = true
                break
            }
            val route = routeCooldown[endpoint]
            val attempt = lock.withLock {
                if (route.until > now()) null else ++route.started
            } ?: continue
            cancellation.ageSeconds = 0
            val bytes = try { send(endpoint, wire, minOf(remaining, ATTEMPT_MS), cancellation) }
            catch (error: IOException) {
                if (closed || cancellation.cancelled || Thread.currentThread().isInterrupted) break
                if (error is InterruptedIOException) timedOut = true
                lock.withLock {
                    if (!closed && !cancellation.cancelled) route.complete(attempt, now() + COOLDOWN_MS)
                }
                continue
            }
            if (closed || cancellation.cancelled || Thread.currentThread().isInterrupted) break
            if (now() >= deadline) {
                timedOut = true
                break
            }
            receivedPayload = true
            try {
                val answer = decode(request, bytes, cancellation.ageSeconds)
                lock.withLock {
                    if (!closed && !cancellation.cancelled) route.complete(attempt, Long.MIN_VALUE)
                }
                val status = if (answer.addresses.isEmpty()) QueryStatus.NO_ADDRESSES else QueryStatus.ADDRESSES
                return QueryResult(QueryReport(status, endpoint, elapsedSince(start)), answer)
            }
            catch (_: IOException) { /* Try another Cloudflare route. */ }
        }
        val status = if (timedOut) QueryStatus.TIMEOUT else QueryStatus.NO_RESPONSE
        return QueryResult(QueryReport(status, elapsedMs = elapsedSince(start)), receivedPayload = receivedPayload)
    }

    private fun elapsedSince(start: Long): Int = (now() - start).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    private fun decode(request: Message, wire: ByteArray, age: Long): Answer {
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
        // RFC 8484 §5.1, adapted from NuvioTV Plus C18 (66be904d).
        fun expires(raw: Long, ceiling: Long) =
            received + 1000 * (raw - age).coerceIn(0L, ceiling)
        var ttl = Long.MAX_VALUE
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
                }.distinct(), expires(minOf(ttl, rr.minOf { it.ttl }), MAX_TTL))
                val negative = msg.getSection(Section.AUTHORITY).filterIsInstance<SOARecord>()
                    .filter { it.dClass == DClass.IN && canonical.subdomain(it.name) }
                    .minOfOrNull { minOf(it.ttl, it.minimum) } ?: 0
                return Answer(emptyList(), expires(minOf(ttl, negative), NEGATIVE_TTL), msg.rcode == Rcode.NXDOMAIN)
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
        internal const val TOTAL_MS = 8000L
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

        internal fun httpAge(values: List<String>): Long {
            val first = values.firstOrNull()?.substringBefore(',')?.trim()
            if (first.isNullOrEmpty() || first.any { it !in '0'..'9' }) return 0
            return first.toLongOrNull() ?: Long.MAX_VALUE
        }

        private fun newCooldowns() = Array(FAMILIES.size) { Array(ENDPOINTS.size) { Route() } }

        internal fun localAddresses(hostname: String): List<InetAddress>? {
            val host = hostname.trimEnd('.').removeSurrounding("[", "]")
            val literal = Address.toByteArray(host, Address.IPv4) ?: Address.toByteArray(host, Address.IPv6)
            if (literal != null) return listOf(InetAddress.getByAddress(literal))
            if (host.equals("localhost", true) || host.endsWith(".localhost", true)) return listOf(
                InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
                InetAddress.getByAddress(ByteArray(16).also { it[15] = 1 }),
            )
            return null
        }

        fun create(now: () -> Long = ::dnsMonotonicMillis): CloudflareDns {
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
            return withTransport(clients, ENDPOINT, now)
        }

        internal fun withTransport(
            clients: List<OkHttpClient>,
            endpointUrl: String,
            now: () -> Long = ::dnsMonotonicMillis,
        ): CloudflareDns =
            CloudflareDns(send = { endpoint, wire, timeout, cancellation ->
                val request = Request.Builder().url(endpointUrl)
                    .header("Accept", DNS_WIRE.toString()).post(wire.toRequestBody(DNS_WIRE)).build()
                val call = clients[endpoint].newCall(request)
                call.timeout().timeout(timeout, TimeUnit.MILLISECONDS)
                cancellation.attach(call)
                try {
                    call.execute().use { response ->
                        val body = response.body
                        if (!response.isSuccessful || body.contentType()?.let { it.type == "application" && it.subtype == "dns-message" } != true)
                            throw IOException("Invalid DoH HTTP response")
                        val source = body.source()
                        if (source.request(MAX_WIRE + 1)) throw IOException("DoH response too large")
                        cancellation.ageSeconds = httpAge(response.headers.values("Age"))
                        source.readByteArray()
                    }
                } finally {
                    cancellation.detach()
                }
            }, now = now, closeTransport = {
                clients.forEach {
                    it.dispatcher.cancelAll()
                    it.connectionPool.evictAll()
                }
            })
    }
}
