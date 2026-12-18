package org.ownersss.tgws.core

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.net.UnknownHostException

class DcSelectionTest {
    @Test fun resolvesWithoutManualAddressAndReusesWinningIp() = runBlocking {
        var now = 0L
        var dns = listOf("a", "b", "c")
        val picked = mutableListOf<String>()
        val tried = mutableListOf<String>()
        DcSelection(this, null, { now }) { dns }.use { dc ->
            suspend fun request() = dc.connect({ ip ->
                tried.add(ip)
                if (ip == "a") delay(150)
                Closeable {}
            }) { ip, _ -> picked.add(ip) }!!.close()
            request()
            assertEquals(listOf("b"), picked)
            tried.clear()
            request()
            assertEquals(listOf("b"), tried)
            dns = listOf("d")
            now += 301_000
            request()
            assertEquals("d", picked.last())
        }
    }

    @Test fun configuredAddressStillWorksIfDnsFails() = runBlocking {
        DcSelection(this, "manual") { throw UnknownHostException() }.use { dc ->
            val link = dc.connect({ ip ->
                assertEquals("manual", ip)
                Closeable {}
            }) { _, _ -> }
            assertNotNull(link)
            link?.close()
        }
        Unit
    }

    @Test fun failedPairAllowsThirdAddress() = runBlocking {
        DcSelection(this, "manual") { listOf("a", "b") }.use { dc ->
            dc.connect({ ip -> if (ip == "b") Closeable {} else null }) { ip, _ ->
                assertEquals("b", ip)
            }!!.close()
        }
    }

    @Test fun cfPausesRetriesAndRecoversWithoutCountingCancellation() {
        var now = 0L
        val cf = CfHealth { now }
        assertTrue(cf.begin())
        assertNull(cf.finish(false))
        assertTrue(cf.begin())
        assertNotNull(cf.finish(false))
        assertFalse(cf.begin())
        now += 60_000
        assertTrue(cf.begin())
        assertFalse(cf.begin())
        assertNull(cf.finish(null))
        assertTrue(cf.begin())
        assertNotNull(cf.finish(true))
        assertTrue(cf.begin())
        assertNull(cf.finish(false))
    }
}
