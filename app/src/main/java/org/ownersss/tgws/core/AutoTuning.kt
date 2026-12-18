package org.ownersss.tgws.core

/** One controller per official WebSocket pool. Called under the pool lock. */
internal class PoolTuner(
    private val clock: () -> Long = ::elapsedMs,
    private val changed: (Int) -> Unit
) {
    var size = 2
        private set
    private var lastUse = clock()
    private var lastChange = lastUse
    private var firstMiss: Long? = null
    private var prepared = false

    fun ready() { prepared = true }

    fun take(hit: Boolean) {
        val now = clock()
        lastUse = now
        // An unreachable route or an empty pool during startup cannot benefit from more sockets.
        if (hit || !prepared || now - lastChange < 5_000 || size >= 4) return
        val previous = firstMiss
        if (previous != null && now - previous <= 15_000) resize(size + 1, now)
        else firstMiss = now
    }

    fun idle() {
        val now = clock()
        if (size > 1 && now - maxOf(lastUse, lastChange) >= 60_000) resize(size - 1, now)
    }

    private fun resize(value: Int, now: Long) {
        size = value
        lastChange = now
        firstMiss = null
        prepared = false
        changed(size)
    }
}

/** Compare socket buffers on one continuous download. No synthetic traffic.
 * The network owns the result, so late samples from a previous network are harmless. */
internal class BufferTuner(
    private val clock: () -> Long = ::elapsedMs,
    private val selected: (Int) -> Unit
) {
    @Volatile var size = 256
        private set
    private var owner: Trial? = null
    private var lastData = 0L
    private var nextReview = Long.MIN_VALUE

    inner class Trial {
        private var start = 0L
        private var total = 0L
        private var index = 0
        private val scores = LongArray(3)
        private var applied = size

        /** Return the requested socket size only when it changes. */
        fun receive(bytes: Long): Int? = synchronized(this@BufferTuner) {
            val now = clock()
            if (owner != null && now - lastData > 1_500) owner = null
            if (owner == null && now >= nextReview && bytes >= 8192) {
                owner = this
                index = 0
                total = 0
                scores.fill(0)
                start = now
                lastData = now
                return@synchronized applySize(steps[index])
            }
            if (owner !== this) return@synchronized applySize(size)
            lastData = now
            total += bytes
            val duration = now - start
            if (duration > 5_000 && total < 131_072) {
                owner = null
                return@synchronized applySize(size)
            }
            if (duration < 350 || total < 131_072) return@synchronized null
            scores[candidates.indexOf(steps[index])] += total * 1000 / duration
            start = now
            total = 0
            index++
            if (index < steps.size) return@synchronized applySize(steps[index])
            // Within 10% of the fastest, prefer the lower memory footprint.
            val peak = scores.max()
            size = candidates[scores.indexOfFirst { it * 10 >= peak * 9 }]
            owner = null
            nextReview = now + 300_000
            selected(size)
            applySize(size)
        }

        private fun applySize(value: Int): Int? {
            if (applied == value) return null
            applied = value
            return value
        }
    }

    private companion object {
        val candidates = intArrayOf(128, 256, 512)
        // Forward and reverse order reduce bias from the connection ramping up.
        val steps = intArrayOf(256, 128, 512, 512, 128, 256)
    }
}
