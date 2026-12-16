package org.ownersss.tgws.core

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable

@OptIn(ExperimentalCoroutinesApi::class)
class RouteRaceTest {
    @Test fun slowPreferredDoesNotBlockWorkingAlternate() = runTest {
        var cancelled = false
        val fast = Closeable {}
        val winner = firstConnected(250, {
            try { delay(3500); null } finally { cancelled = true }
        }, { delay(80); fast })
        assertSame(fast, winner)
        assertTrue(cancelled)
        assertEquals(330L, currentTime)
    }

    @Test fun fastSuccessSkipsAlternateAndEarlyFailureSkipsDelay() = runTest {
        val link = Closeable {}
        assertSame(link, firstConnected(250, { link }, { error("unexpected alternate") }))
        assertSame(link, firstConnected(250, { null }, { link }))
        assertNull(firstConnected<Closeable>(250, { null }, { null }))
        assertEquals(0L, currentTime)
    }

    @Test fun concurrentSuccessClosesUnusedLink() = runTest {
        var closed = 0
        val link = firstConnected(250, { delay(300); Closeable { closed++ } },
            { delay(50); Closeable { closed++ } })
        assertEquals(1, closed)
        requireNotNull(link).close()
        assertEquals(2, closed)
    }
}
