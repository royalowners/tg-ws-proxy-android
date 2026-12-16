package org.ownersss.tgws.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ListenerWatchdogTest {
    @Test fun silentFailureTriggersOneDelayedRecovery() = runTest {
        var alive = true
        var recovered = 0
        var pending = false
        val job = launch {
            watchListener(CompletableDeferred(), { alive }, { pending = true; true }) { recovered++ }
        }
        advanceTimeBy(6000)
        assertFalse(pending)
        alive = false
        advanceTimeBy(4500)
        assertTrue(pending)
        assertEquals(0, recovered)
        job.join()
        assertEquals(1, recovered)
    }

    @Test fun explicitStopCancelsRecoveryAfterFailureCallback() = runTest {
        val failed = CompletableDeferred<Unit>()
        var pending = false
        val job = launch {
            watchListener(failed, { true }, { pending = true; true }) { fail("Unexpected restart") }
        }
        runCurrent()
        failed.complete(Unit)
        runCurrent()
        assertTrue(pending)
        job.cancel()
        job.join()
    }

    @Test fun staleOwnerDoesNotRestart() = runTest {
        watchListener(CompletableDeferred(Unit), { false }, { false }) { fail("Unexpected restart") }
    }
}
