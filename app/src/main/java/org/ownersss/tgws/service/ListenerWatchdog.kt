package org.ownersss.tgws.service

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Match Flowseal's 5 s health check and 1 s rebind delay. No loopback probe or artificial traffic. */
internal suspend fun watchListener(
    failure: Deferred<Unit>,
    listening: () -> Boolean,
    beginRecovery: () -> Boolean,
    recover: suspend () -> Unit
) {
    while (listening()) {
        if (withTimeoutOrNull(5000L) { failure.await() } != null) break
    }
    if (!beginRecovery()) return
    delay(1000L)
    recover()
}
