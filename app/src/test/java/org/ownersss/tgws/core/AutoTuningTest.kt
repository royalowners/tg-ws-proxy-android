package org.ownersss.tgws.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AutoTuningTest {
    @Test fun onlyGrowWorkingPoolsOnBurstDemandThenShrinkOnIdle() {
        var time = 0L
        val changes = mutableListOf<Int>()
        val pool = PoolTuner({ time }) { changes.add(it) }
        time = 10_000
        repeat(5) { pool.take(false) }
        assertEquals(2, pool.size)
        repeat(4) {
            pool.ready()
            time += 5_000
            pool.take(false)
            pool.take(false)
        }
        assertEquals(4, pool.size)
        repeat(4) {
            time += 60_000
            pool.idle()
        }
        assertEquals(listOf(3, 4, 3, 2, 1), changes)
    }

    @Test fun downloadComparesAllSizesAndSharesWinnerWithOtherSockets() {
        var time = 0L
        val changes = mutableListOf<Int>()
        val tuner = BufferTuner({ time }) { changes.add(it) }
        val trial = tuner.Trial()
        val other = tuner.Trial()
        var current = 256
        fun compare() {
            trial.receive(8192)?.let { current = it }
            repeat(6) {
                time += 400
                val bytes = if (current == 512) 600_000L else 200_000L
                trial.receive(bytes)?.let { current = it }
            }
        }
        compare()
        assertEquals(listOf(512), changes)
        assertEquals(512, current)
        assertEquals(512, other.receive(1024))
        repeat(6) {
            time += 500
            assertNull(other.receive(200_000))
        }
        time += 300_000
        other.receive(8192)
        repeat(6) {
            time += 400
            other.receive(200_000)
        }
        assertEquals(listOf(512, 128), changes)
    }

    @Test fun burstsAndLongPausesDoNotSelectAFalseWinner() {
        var time = 0L
        val tuner = BufferTuner({ time }) { fail() }
        val trial = tuner.Trial()
        repeat(12) {
            time += 3_000
            trial.receive(200_000)
        }
        assertEquals(256, tuner.size)
    }

    @Test fun networkChangeResetsBufferAndManualModeStaysUntouched() = runBlocking {
        val config = EngineConfig(autopilot = true, poolSize = 0, bufferKb = 64, fallbackCfproxy = false)
        WsRoutes(config, this, {}, { error("Disabled fallback") }, {}).use { routes ->
            val before = routes.bufferTuner()!!
            routes.reset(true)
            assertNotSame(before, routes.bufferTuner())
            H2Pool({}).use { assertNull(routes.fallback(2, true, it)) }
            assertEquals(64, config.bufferKb)
        }
        WsRoutes(config.copy(autopilot = false), this, {}, { emptyList() }, {}).use {
            assertNull(it.bufferTuner())
        }
    }
}
