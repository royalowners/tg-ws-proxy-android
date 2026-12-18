package org.ownersss.tgws.core

import java.io.Closeable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutopilotTest {
    @Test fun mediaRacesSecurePathsButWaitsForHttp2FailureBeforePlain() = runTest {
        val h2 = Closeable {}
        val ws = Closeable {}
        val pilot = Autopilot { currentTime }
        val choices = mutableListOf<Boolean>()
        repeat(2) {
            assertSame(ws, pilot.media({ delay(300); h2 }, { delay(80); ws }) { alt, _ -> choices.add(alt) })
        }
        assertEquals(160L, currentTime)
        assertEquals(listOf(true), choices)
        var plain = false
        val fallback: suspend (suspend () -> Unit) -> Closeable = { wait ->
            wait()
            plain = true
            ws
        }
        assertSame(h2, pilot.media({ delay(50); h2 }, fallback) { _, _ -> })
        assertFalse(plain)
        assertSame(ws, pilot.media({ delay(50); null }, fallback) { _, _ -> })
        assertTrue(plain)
    }

    @Test fun backupOrderRespectsEligibilityFailuresAndExpiry() {
        var now = 0L
        val rank = BackupRanking { now }
        val nodes = listOf("slow", "unknown", "fast")
        rank.record("slow", 1800)
        rank.record("fast", 90)
        assertEquals(listOf("fast", "unknown", "slow"), rank.order(nodes))
        rank.record("fast", null)
        assertEquals(listOf("unknown", "slow", "fast"), rank.order(nodes))
        now += 30_001
        assertEquals(listOf("unknown", "fast", "slow"), rank.order(nodes))
        now += 300_000
        assertEquals(nodes, rank.order(nodes))
        rank.record("fast", 90)
        assertEquals(nodes.take(2), rank.order(nodes.take(2)))
    }

    @Test fun learnsDnsAvoidsExtraRequestsAndRetestsAfterFiveMinutes() = runTest {
        val pilot = Autopilot { currentTime }
        val calls = mutableListOf<Boolean>()
        val choices = mutableListOf<Boolean>()
        var dnsFast = true
        suspend fun request() {
            pilot.connect({ dns ->
                calls.add(dns)
                delay(if (dns == dnsFast) 50L else 400L)
                Closeable {}
            }) { dns, ms ->
                assertEquals(50L, ms)
                choices.add(dns)
            }!!.close()
        }
        repeat(2) { request() }
        assertEquals(100L, currentTime)
        assertEquals(4, calls.size)
        calls.clear()
        request()
        assertEquals(listOf(true), calls)
        advanceTimeBy(300_000)
        dnsFast = false
        request()
        assertEquals(listOf(true), choices)
        request()
        assertEquals(listOf(true, false), choices)
        calls.clear()
        request()
        assertEquals(listOf(false), calls)
    }

    @Test fun immediateFailureDoesNotWaitForDelayAndIsolatedLossDoesNotFlipPreference() = runTest {
        val pilot = Autopilot { currentTime }
        val choices = mutableListOf<Boolean>()
        suspend fun request(available: Boolean?) = pilot.connect({ dns ->
            if (dns == available) Closeable {} else null
        }) { dns, _ -> choices.add(dns) }
        repeat(2) { request(false)!!.close() }
        request(true)!!.close()
        request(false)!!.close()
        assertNull(request(null))
        assertEquals(listOf(false), choices)
        assertEquals(0L, currentTime)
    }
}
