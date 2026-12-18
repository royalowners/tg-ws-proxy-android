package org.ownersss.tgws.core

import kotlinx.coroutines.*
import java.io.Closeable
import java.io.IOException

/** One Telegram hostname per network. DNS runs off the dialing coroutine so a
 * slow resolver cannot hold up an already working configured address. */
internal class DcSelection(
    private val scope: CoroutineScope,
    private val configured: String?,
    private val clock: () -> Long = ::elapsedMs,
    private val resolve: () -> List<String>
) : Closeable {
    private var lookup: Deferred<List<String>>? = null
    private var refreshAt = Long.MIN_VALUE
    private var reviewAt = Long.MIN_VALUE
    private var preferred = configured
    private var reported: String? = null
    private var cursor = 0
    private var closed = false

    @Synchronized private fun lookup(): Deferred<List<String>>? {
        if (closed) return null
        val now = clock()
        lookup?.let { if (!it.isCompleted || now < refreshAt) return it }
        refreshAt = now + 30_000
        return scope.async(Dispatchers.IO) {
            val ips = try { resolve().distinct().take(8) } catch (_: IOException) { emptyList() }
            if (ips.isNotEmpty()) synchronized(this@DcSelection) {
                refreshAt = clock() + 300_000
                if (preferred != configured && preferred !in ips) preferred = configured
            }
            ips
        }.also { lookup = it }
    }

    suspend fun <T : Closeable> connect(
        dial: suspend (String) -> T?,
        changed: (String, Long) -> Unit
    ): T? {
        val query = lookup() ?: return null
        val (first, delay) = synchronized(this) {
            val now = clock()
            val probe = now >= reviewAt
            if (probe) reviewAt = now + 300_000
            preferred to if (probe || preferred == null) 0L else 180L
        }
        suspend fun addresses(): List<String> = withTimeoutOrNull(1_500) { query.await() }.orEmpty()
        val initial = if (first != null && first == configured) first else {
            val fresh = addresses()
            first?.takeIf { fresh.isEmpty() || it in fresh } ?: fresh.firstOrNull() ?: configured ?: return null
        }
        class Result(val link: T, val ip: String, val ms: Long) : Closeable by link
        suspend fun attempt(ip: String): Result? {
            val start = clock()
            val link = dial(ip) ?: return null
            return Result(link, ip, (clock() - start).coerceAtLeast(1))
        }
        var second: String? = null
        val winner = firstConnected(delay, { attempt(initial) }, {
            val others = (listOfNotNull(configured) + addresses()).distinct() - initial
            if (others.isEmpty()) return@firstConnected null
            val index = synchronized(this) { (cursor++ and Int.MAX_VALUE) % others.size }
            second = others[index]
            attempt(others[index])
        }) ?: run {
            // Both paths failed. Try one more DNS address before moving to external relays.
            if (!query.isCompleted) return null
            val extra = addresses().firstOrNull { it != initial && it != second } ?: return null
            attempt(extra) ?: return null
        }
        try {
            val announce = synchronized(this) {
                preferred = winner.ip
                val notify = !closed && reported != winner.ip
                reported = winner.ip
                notify
            }
            if (announce) changed(winner.ip, winner.ms)
            return winner.link
        } catch (e: Throwable) {
            winner.close()
            throw e
        }
    }

    @Synchronized override fun close() {
        closed = true
        lookup?.cancel()
    }
}

/** Suppress repeated long CFProxy timeouts, then allow one recovery probe. */
internal class CfHealth(private val clock: () -> Long = ::elapsedMs) {
    private var failures = 0
    private var retryAt = Long.MIN_VALUE
    private var probing = false

    @Synchronized fun begin(): Boolean {
        if (clock() < retryAt || probing) return false
        probing = failures >= 2
        return true
    }

    @Synchronized fun finish(success: Boolean?): String? {
        probing = false
        if (success == null) return null
        if (success) {
            val recovered = failures >= 2
            failures = 0
            retryAt = Long.MIN_VALUE
            return if (recovered) "снова доступен" else null
        }
        if (++failures < 2 || clock() < retryAt) return null
        retryAt = clock() + 60_000
        return "пауза на 60 с после ошибок"
    }
}
