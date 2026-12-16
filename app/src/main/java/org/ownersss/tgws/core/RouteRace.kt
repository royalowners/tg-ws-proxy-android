package org.ownersss.tgws.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable

// Race only the connection handshake. The client payload goes to the winner alone.
internal suspend fun <T : Closeable> firstConnected(
    delayMs: Long,
    preferred: suspend () -> T?,
    alternate: suspend () -> T?
): T? {
    val results = Channel<T?>(2, onUndeliveredElement = { it?.close() })
    val failed = CompletableDeferred<Unit>()
    var winner: T? = null
    try {
        coroutineScope {
            val first = launch {
                val link = preferred()
                results.send(link)
                if (link == null) failed.complete(Unit)
            }
            val second = launch {
                withTimeoutOrNull(delayMs) { failed.await() }
                results.send(alternate())
            }
            try {
                winner = results.receive() ?: results.receive()
            } finally {
                first.cancel()
                second.cancel()
            }
        }
        return winner
    } catch (e: Throwable) {
        winner?.close()
        throw e
    } finally {
        results.cancel()
    }
}
