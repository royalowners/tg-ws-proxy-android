package org.ownersss.tgws.core

/** Only a timeout can switch the automatic CF route to port 80. Retry TLS after recovery. */
internal class CfPreference(private val config: EngineConfig, private val clock: () -> Long = ::elapsedMs) {
    @Volatile private var preferPlainUntil = Long.MIN_VALUE
    fun tlsFirst() = !config.disableSecure && (config.cfTlsOnly || clock() >= preferPlainUntil)
    // A single user domain may still be cooling down after a previous timeout.
    // Only automatic mode can try its other port.
    fun initialTls(single: Boolean, secureAvailable: Boolean, plainAvailable: Boolean): Boolean {
        val first = tlsFirst()
        val available = if (first) secureAvailable else plainAvailable
        return if (single && !available) tls(first, 1) else first
    }

    suspend fun worker(attempt: suspend (tls: Boolean, failure: (WsFailure) -> Unit) -> WsLink?,
                       failed: (WsFailure) -> Unit): WsLink? {
        val first = tlsFirst()
        for (index in 0..1) {
            val secure = tls(first, index)
            var failure: WsFailure? = null
            attempt(secure) { failure = it }?.let {
                success(secure)
                return it
            }
            val error = failure ?: return null // Network reset or deadline reached.
            if (index == 0 && error.error is java.net.SocketTimeoutException && tls(first, 1) != first) continue
            failed(error)
            break
        }
        return null
    }
    fun tls(first: Boolean, timeouts: Int) = when {
        config.cfTlsOnly -> true
        config.disableSecure -> false
        else -> first xor (timeouts % 2 == 1)
    }
    fun success(tls: Boolean) {
        preferPlainUntil = if (tls) Long.MIN_VALUE else clock() + 30_000L
    }
}

/** Successful routes are sticky per DC. A changed domain list invalidates removed hosts. */
internal class Balancer(private val clock: () -> Long = ::elapsedMs) {
    private val preferred = mutableMapOf<Int, String>()
    private val cooldown = mutableMapOf<String, Long>()
    private val probing = mutableSetOf<String>()

    @Synchronized fun candidates(dc: Int, domains: List<String>): List<String> {
        val now = clock()
        val names = domains.distinct()
        preferred.values.retainAll(names.toSet())
        cooldown.keys.retainAll(names.toSet())
        val choices = names.filter { it !in probing && (cooldown[it] ?: Long.MIN_VALUE) <= now }
        if (choices.isEmpty()) return emptyList()
        val first = preferred.getOrPut(dc) { choices.random() }
        return choices.shuffled().sortedByDescending { it == first }
    }

    /** Only one request tests a route after its cooling period. */
    @Synchronized fun acquire(name: String): Boolean {
        val until = cooldown[name] ?: return true
        return clock() >= until && probing.add(name)
    }

    @Synchronized fun finish(name: String, timeout: Boolean) {
        probing.remove(name)
        if (timeout) cooldown[name] = clock() + 30_000L
        else if ((cooldown[name] ?: Long.MAX_VALUE) <= clock()) cooldown.remove(name)
    }

    @Synchronized fun remember(dc: Int, name: String) {
        preferred[dc] = name
        cooldown.remove(name)
    }
}

internal class WorkerLimits(
    private val clock: () -> Long = ::elapsedMs,
    private val utc: () -> Long = System::currentTimeMillis
) {
    private val retry = mutableMapOf<String, Long>()
    // Quotas belong to the Worker account, not to the current network.
    private val exhausted = mutableMapOf<String, Long>()

    @Synchronized fun available(domains: List<String>): List<String> {
        val now = clock()
        val wall = utc()
        return domains.distinct().filter {
            (retry[it] ?: Long.MIN_VALUE) <= now && (exhausted[it] ?: Long.MIN_VALUE) <= wall
        }.shuffled()
    }

    @Synchronized fun failed(name: String, status: Int?) {
        when {
            status == 429 -> exhausted[name] = (utc() / 86_400_000L + 1) * 86_400_000L
            status == null || status >= 500 -> retry[name] = clock() + 60_000L
        }
    }

    @Synchronized fun networkChanged() = retry.clear()
}
