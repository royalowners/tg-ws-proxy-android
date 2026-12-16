package org.ownersss.tgws.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal fun elapsedMs() = System.nanoTime() / 1_000_000L

internal class EngineStats {
    private val counters = ConcurrentHashMap<String, AtomicLong>()
    fun count(name: String) = add(name, 1)
    fun add(name: String, delta: Long) {
        counters.computeIfAbsent(name) { AtomicLong() }.addAndGet(delta)
    }

    fun snapshot() = counters.mapValues { it.value.get() }.toSortedMap()
    fun summary(): List<String> = snapshot().entries.chunked(7).map { entries ->
        entries.joinToString(" ", "Σ ") { "${it.key}=${it.value}" }
    }
}

/** Suppress simultaneous TCP dials to the same unreachable destination. */
internal class TcpBackoff(private val now: () -> Long = ::elapsedMs) {
    private data class Attempt(var failures: Int = 0, var until: Long = Long.MIN_VALUE)
    private val states = mutableMapOf<String, Attempt>()

    @Synchronized fun begin(host: String): Boolean {
        val state = states.getOrPut(host) { Attempt() }
        if (state.until > now()) return false
        state.until = Long.MAX_VALUE
        return true
    }

    @Synchronized fun success(host: String) { states.remove(host) }
    @Synchronized fun failure(host: String): Int {
        val state = states[host] ?: return 0
        val seconds = minOf(3600, 30 shl minOf(7, state.failures++))
        state.until = now() + seconds * 1000L
        return seconds
    }
}

internal class SessionTrace(private val log: (String) -> Unit, private val label: String) {
    private val opened = elapsedMs()
    private var bytesUp = 0L
    private var bytesDown = 0L
    private var firstInput: Long? = null
    private var firstReply: Long? = null
    private var awaiting: Long? = null
    private var longest = 0L
    private var slowestWrite = 0L

    @Synchronized fun input() {
        val now = elapsedMs()
        if (firstInput == null) firstInput = now
        if (awaiting == null) awaiting = now
    }

    @Synchronized fun record(up: Long, down: Long) {
        bytesUp += up
        bytesDown += down
        if (down > 0) {
            val now = elapsedMs()
            if (firstReply == null) firstInput?.let { firstReply = now - it }
            awaiting?.let { longest = maxOf(longest, now - it) }
            awaiting = null
        }
    }

    @Synchronized fun writeTime(ms: Long) { slowestWrite = maxOf(ms, slowestWrite) }

    @Synchronized fun report() {
        val now = elapsedMs()
        log("$label · ${now - opened} мс · ↑$bytesUp ↓$bytesDown · первый ответ ${firstReply ?: "—"} мс · " +
            "пауза ${maxOf(longest, awaiting?.let { now - it } ?: 0L)} мс · запись $slowestWrite мс")
    }
}
