package com.nuvio.app.core.network

// Adapted from Nuvio Native Legacy by Mauro Trindade (GPL-3.0), revision 8425838a2.

import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class DnsDiagnostic(
    private val now: () -> Long = ::dnsMonotonicMillis,
    private val launch: (() -> Unit) -> Unit = { task ->
        thread(name = "nuvio-doh-test", isDaemon = true) { task() }
    }
) {
    enum class Phase { IDLE, RUNNING, DONE, NETWORK_CHANGED }
    enum class Outcome { WORKING, PARTIAL, NO_ADDRESSES, NO_RESPONSE }

    data class Snapshot(
        val attempt: Int = 0,
        val phase: Phase = Phase.IDLE,
        val result: CloudflareDns.Probe = CloudflareDns.Probe(),
        val inProgress: Boolean = phase == Phase.RUNNING,
    )

    private val state = MutableStateFlow(Snapshot())
    val snapshots = state.asStateFlow()
    private var running: Snapshot? = null

    fun start(probe: (Long) -> CloudflareDns.Probe) {
        val started = now()
        val pending = synchronized(this) {
            val previous = state.value
            if (running != null) return
            val attempt = if (previous.attempt == Int.MAX_VALUE) 1 else previous.attempt + 1
            Snapshot(attempt, Phase.RUNNING).also {
                running = it
                state.value = it
            }
        }
        fun failed() = CloudflareDns.Probe(elapsedMs = (now() - started).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
        try {
            launch {
                val result = try {
                    probe(started)
                } catch (_: Exception) {
                    failed()
                }
                finish(pending, result)
            }
        } catch (_: Exception) {
            finish(pending, failed())
        }
    }

    @Synchronized
    private fun finish(pending: Snapshot, result: CloudflareDns.Probe) {
        if (running !== pending) return
        running = null
        val current = state.value
        state.value = if (current === pending) {
            pending.copy(phase = Phase.DONE, result = result, inProgress = false)
        } else {
            current.copy(inProgress = false)
        }
    }

    @Synchronized
    fun networkChanged() {
        val attempt = state.value.attempt
        if (attempt != 0) state.value = Snapshot(attempt, Phase.NETWORK_CHANGED, inProgress = running != null)
    }

    companion object {
        fun outcome(result: CloudflareDns.Probe): Outcome {
            val a = result.a.status
            val aaaa = result.aaaa.status
            return when {
                a == CloudflareDns.QueryStatus.ADDRESSES && aaaa == a -> Outcome.WORKING
                a == CloudflareDns.QueryStatus.NO_ADDRESSES && aaaa == a -> Outcome.NO_ADDRESSES
                !a.validReply && !aaaa.validReply -> Outcome.NO_RESPONSE
                else -> Outcome.PARTIAL
            }
        }
    }
}
