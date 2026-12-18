package org.ownersss.tgws.core

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.Closeable
import java.util.ArrayDeque

/** One queue per (DC, media, test) or one per Worker destination. */
internal class WsPool(
    scope: CoroutineScope,
    private val capacity: Int,
    private val lifetimeMs: Long,
    private val clock: () -> Long = ::elapsedMs,
    private val tuner: PoolTuner? = null,
    private val connect: suspend () -> WsLink?
) : Closeable {
    private class Entry(val link: WsLink, val createdAt: Long)
    private val idle = ArrayDeque<Entry>()
    private val refill = Channel<Unit>(Channel.CONFLATED)
    private var closed = false
    private val job = scope.launch(start = CoroutineStart.LAZY) {
        var failures = 0
        var nextAttempt = Long.MIN_VALUE
        while (isActive) {
            val deficit = synchronized(this@WsPool) {
                prune()
                tuner?.idle()
                val desired = tuner?.size ?: capacity
                while (idle.size > desired) idle.removeFirst().link.close()
                desired - idle.size
            }
            if (deficit > 0 && clock() >= nextAttempt) {
                val connected = coroutineScope {
                    List(deficit) {
                        async {
                            val link = connect() ?: return@async false
                            synchronized(this@WsPool) {
                                if (isActive && !closed && link.ready) {
                                    tuner?.ready()
                                    idle.addLast(Entry(link, clock()))
                                    true
                                } else {
                                    link.close()
                                    false
                                }
                            }
                        }
                    }.awaitAll().any { it }
                }
                if (connected) {
                    failures = 0
                    nextAttempt = Long.MIN_VALUE
                } else {
                    nextAttempt = clock() + backoff(failures++)
                }
            }
            val now = clock()
            val untilExpiry = synchronized(this@WsPool) {
                idle.peekFirst()?.let { it.createdAt + lifetimeMs - now } ?: 5_000L
            }
            val untilRetry = if (nextAttempt > now) nextAttempt - now else 5_000L
            withTimeoutOrNull(minOf(5_000L, untilExpiry, untilRetry).coerceAtLeast(1)) {
                refill.receive()
            }
        }
    }

    fun warmup() { job.start() }

    @Synchronized fun take(): WsLink? {
        if (closed) return null
        prune()
        val link = idle.pollFirst()?.link
        tuner?.take(link != null)
        warmup()
        if (link != null || tuner != null) refill.trySend(Unit)
        return link
    }

    private fun prune() {
        val now = clock()
        val iterator = idle.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (!entry.link.ready || now - entry.createdAt >= lifetimeMs) {
                iterator.remove()
                entry.link.close()
            }
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        job.cancel()
        idle.forEach { it.link.close() }
        idle.clear()
    }

    companion object {
        internal fun backoff(failures: Int) = minOf(3_600_000L, 1_000L shl minOf(failures, 12))
    }
}
