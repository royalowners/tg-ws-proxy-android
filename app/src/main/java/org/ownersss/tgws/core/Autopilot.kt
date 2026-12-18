package org.ownersss.tgws.core

import java.io.Closeable
import kotlinx.coroutines.CompletableDeferred

/** Reorder eligible fallback nodes using actual handshakes, without speculative
 * requests to third parties. Keep separate scores for each DC and transport. */
internal class BackupRanking(private val clock: () -> Long = ::elapsedMs) {
    private data class Sample(val ms: Long, val until: Long)
    private val samples = mutableMapOf<String, Sample>()

    @Synchronized fun order(names: List<String>): List<String> {
        val now = clock()
        samples.keys.retainAll(names.toSet())
        samples.entries.removeAll { it.value.until <= now }
        // Prefer a proven fast node. Try an unmeasured one before a slow node.
        return names.sortedBy { samples[it]?.ms ?: 1_000L }
    }

    @Synchronized fun record(name: String, ms: Long?) {
        val previous = samples[name]?.ms
        val score = when {
            ms == null -> Long.MAX_VALUE
            previous == null || previous == Long.MAX_VALUE -> ms
            else -> (2 * previous + ms) / 3
        }
        samples[name] = Sample(score, clock() + if (ms == null) 30_000L else 300_000L)
    }
}

/** One Telegram endpoint on one network. Only existing handshake requests train it. */
internal class Autopilot(private val clock: () -> Long = ::elapsedMs) {
    private data class Plan(val alternate: Boolean, val delayMs: Long)
    private class Result<T : Closeable>(val link: T, val alternate: Boolean, val ms: Long) : Closeable by link

    private var preferAlternate: Boolean? = null
    private var challenges = 0
    private var latency = 0L
    private var probes = 0
    private var reviewAt = Long.MIN_VALUE

    @Synchronized private fun plan(): Plan {
        val now = clock()
        if (now >= reviewAt) {
            // Limit parallel probes even when an entire pool is refilled at once.
            probes = 2
            reviewAt = now + 300_000
        }
        val delay = if (probes > 0) {
            probes--
            0L
        } else if (latency == 0L) 250L else (latency * 3 / 2).coerceIn(80L, 250L)
        return Plan(preferAlternate == true, delay)
    }

    @Synchronized private fun record(alternate: Boolean, ms: Long): Boolean {
        if (preferAlternate == alternate) {
            challenges = 0
            latency = (latency * 3 + ms) / 4
            return false
        }
        // Serve even a single faster result immediately, but don't flip the
        // starting order on transient jitter. The next request breaks the tie.
        if (preferAlternate != null && ++challenges < 2) {
            probes = maxOf(1, probes)
            return false
        }
        preferAlternate = alternate
        challenges = 0
        latency = ms
        return true
    }

    /** A plaintext WebSocket fallback must never preempt a working TLS route. */
    suspend fun media(
        http2: suspend () -> Closeable?,
        webSocket: suspend (beforePlain: suspend () -> Unit) -> Closeable?,
        changed: (Boolean, Long) -> Unit
    ): Closeable? {
        val h2Failed = CompletableDeferred<Unit>()
        return connect({ ws ->
            if (ws) webSocket { h2Failed.await() }
            else http2().also { if (it == null) h2Failed.complete(Unit) }
        }, changed)
    }

    suspend fun <T : Closeable> connect(
        dial: suspend (alternate: Boolean) -> T?,
        changed: (alternate: Boolean, ms: Long) -> Unit
    ): T? {
        val order = plan()
        suspend fun attempt(alternate: Boolean): Result<T>? {
            val start = clock()
            val link = dial(alternate) ?: return null
            return Result(link, alternate, (clock() - start).coerceAtLeast(1L))
        }
        val best = firstConnected(order.delayMs, { attempt(order.alternate) }, { attempt(!order.alternate) })
            ?: return null
        try {
            if (record(best.alternate, best.ms)) changed(best.alternate, best.ms)
            return best.link
        } catch (e: Throwable) {
            best.close()
            throw e
        }
    }
}
