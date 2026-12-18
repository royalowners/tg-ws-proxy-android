package org.ownersss.tgws.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** All route choices are scoped to one engine, never to the process or OS resolver. */
internal class WsRoutes(
    private val options: EngineConfig,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
    private val domains: () -> List<String>,
    private val metric: (String) -> Unit,
    private val target: ((String) -> String)? = null
) : Closeable {
    private val http = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build().apply {
            dispatcher.maxRequestsPerHost = 32
        }
    private val limits = WorkerLimits()
    private val workers = options.effectiveWorkerDomains.distinct()
    private val poolSize = options.poolSize
    @Volatile private var network: Network? = Network()

    /** Separate network epochs prevent late failures poisoning a new connection. */
    private inner class Network : Closeable {
        val balancer = Balancer()
        val plainBalancer = Balancer()
        val preference = CfPreference(options)
        val workerPreference = CfPreference(options)
        val retryAt = ConcurrentHashMap<String, Long>()
        val pilots = ConcurrentHashMap<String, Autopilot>()
        val addresses = ConcurrentHashMap<String, DcSelection>()
        val cfHealth = ConcurrentHashMap<String, CfHealth>()
        val buffers = if (options.autopilot) BufferTuner { kb ->
            if (active) log("Автопилот · по скорости загрузки выбран буфер $kb КБ")
        } else null
        private val rankings = ConcurrentHashMap<String, BackupRanking>()
        fun ranking(key: String) = if (options.autopilot) rankings.getOrPut(key) { BackupRanking() } else null
        private val pools = mutableMapOf<String, WsPool>()
        // Each warm-up can race two handshakes. Keep dispatcher slots available
        // for foreground connections even with all six DCs at the largest size.
        private val warmups = Semaphore(8)
        private val pending = mutableSetOf<WsLink>()
        val active get() = network === this && scope.isActive

        @Synchronized fun pool(key: String, worker: Boolean, connect: suspend () -> WsLink?): WsPool? {
            if (!active || target != null || poolSize == 0) return null
            return pools.getOrPut(key) {
                val tuner = if (options.autopilot && !worker) PoolTuner { size ->
                    if (active) log("Автопилот · $key · размер пула $size")
                } else null
                WsPool(scope, if (worker) 1 else poolSize, if (worker) 100_000 else 120_000, tuner = tuner) {
                    warmups.withPermit { if (active) connect() else null }
                }
            }
        }

        suspend fun dial(
            url: String, timeout: Long, address: String? = null,
            failed: (WsFailure) -> Unit
        ): WsLink? {
            val link = WsLink()
            synchronized(this) {
                if (!active) return null
                pending.add(link)
            }
            var adopted = false
            try {
                val request = Request.Builder().url(url).header("Sec-WebSocket-Protocol", "binary").build()
                val client = if (address == null) http else {
                    // Only replace the route. TLS SNI, hostname checks and HTTP Host
                    // remain bound to the original Telegram hostname.
                    http.newBuilder().dns(object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> =
                            if (hostname == request.url.host) listOf(InetAddress.getByName(address))
                            else Dns.SYSTEM.lookup(hostname)
                    }).build()
                }
                link.open(client, request, timeout)
                synchronized(this) {
                    if (!active || !link.ready) return null
                    pending.remove(link)
                    adopted = true
                }
                return link
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (active) {
                    metric("ws_errors")
                    failed(e as? WsFailure ?: WsFailure(null, e))
                }
                return null
            } finally {
                if (!adopted) {
                    synchronized(this) { pending.remove(link) }
                    link.close()
                }
            }
        }

        override fun close() {
            addresses.values.forEach { it.close() }
            val stale = synchronized(this) {
                (pools.values.toList() + pending.toList()).also { pools.clear(); pending.clear() }
            }
            stale.forEach { it.close() }
        }
    }

    private fun officialPool(net: Network, dc: Int, media: Boolean, test: Boolean) =
        if (options.dcRedirects[dc] == null) null else net.pool(
            "DC$dc · " + (if (media) "медиа" else "сообщения") + (if (test) " · тест" else ""), false
        ) {
            direct(net, dc, media, test, warming = true)
        }

    private fun workerPool(net: Network, dc: Int, dst: String) =
        net.pool("worker:$dc:$dst", true) { connectWorker(net, dc, dst, warming = true) }

    fun bufferTuner() = network?.buffers

    fun warmup() {
        val net = network ?: return
        if (options.autopilot) {
            val pool = if (poolSize == 0) "выключен" else "1–4 соединения по нагрузке"
            log("Автопилот · пул $pool · начальный буфер 256 КБ")
        }
        if (target != null || poolSize == 0) return
        val destinations = if (options.forceTestDc) DC_TEST_IPS else DC_DEFAULT_IPS
        for ((dc, dst) in destinations) {
            if (dc in options.dcRedirects) {
                officialPool(net, dc, false, options.forceTestDc)?.warmup()
                officialPool(net, dc, true, options.forceTestDc)?.warmup()
            } else if (!options.forceTestDc && workers.isNotEmpty()) {
                workerPool(net, dc, dst)?.warmup()
            }
        }
    }

    suspend fun primary(dc: Int, media: Boolean, test: Boolean): WsLink? {
        val net = network ?: return null
        officialPool(net, dc, media, test)?.let {
            val link = it.take()
            metric(if (link == null) "pool_misses" else "pool_hits")
            if (link != null) return link
        }
        return direct(net, dc, media, test, warming = false)
    }

    private suspend fun direct(net: Network, dc: Int, media: Boolean, test: Boolean, warming: Boolean): WsLink? {
        val id = if (dc == 203) 2 else dc
        val path = if (test) "/apiws_test" else "/apiws"
        val address = options.dcRedirects[dc]
        val hosts = if (media) listOf("kws$id-1", "kws$id") else listOf("kws$id")
        for (prefix in hosts) {
            if (!net.active) return null
            val host = "$prefix.web.telegram.org"
            val url = target?.invoke(host) ?: "wss://$host$path"
            suspend fun attempt(ip: String?, timeout: Long): WsLink? {
                val route = "$host:$ip:$test"
                if (!warming && (net.retryAt[route] ?: Long.MIN_VALUE) > elapsedMs()) return null
                val link = net.dial(url, timeout, ip) {
                    if (target == null) net.retryAt[route] = elapsedMs() + 30_000
                    if (!warming) log("DC$dc · WebSocket: ${webSocketFailure(it.error)}")
                }
                if (link != null) net.retryAt.remove(route)
                return link
            }
            val hasBackup = workers.isNotEmpty() || (!test && options.fallbackCfproxy)
            val dnsTimeout = if (!warming && hasBackup && target == null) 2_000L else 4_000L
            val link = if (options.autopilot && !test && target == null) {
                val picker = net.addresses.getOrPut("$dc:$media:$host") {
                    DcSelection(scope, address) {
                        Dns.SYSTEM.lookup(host).mapNotNull { it.hostAddress }
                    }
                }
                picker.connect(dial = { ip ->
                    attempt(ip, if (ip == address) (if (warming) 8_000L else 3_500L) else dnsTimeout)
                }) { ip, ms ->
                    val kind = if (media) "медиа" else "сообщения"
                    if (net.active) log("Автопилот · DC$dc · $kind · $ip · $ms мс")
                }
            } else if (address != null && target == null) {
                firstConnected(
                    delayMs = if (warming) 750L else 250L,
                    preferred = { attempt(address, if (warming) 8_000 else 3_500) },
                    alternate = { attempt(null, dnsTimeout) }
                )
            } else attempt(null, dnsTimeout)
            if (link != null) return link
        }
        return null
    }

    suspend fun worker(dc: Int, dst: String, test: Boolean): WsLink? {
        val net = network ?: return null
        if (workers.isEmpty() || target != null) return null
        if (!test) workerPool(net, dc, dst)?.let {
            val link = it.take()
            metric(if (link == null) "cf_pool_misses" else "cf_pool_hits")
            if (link != null) return link
        }
        return connectWorker(net, dc, dst, warming = false)
    }

    private suspend fun connectWorker(net: Network, dc: Int, dst: String, warming: Boolean): WsLink? {
        val deadline = elapsedMs() + if (warming) 8_000L else 6_000L
        val ranking = net.ranking("worker:$dc:$dst")
        val available = limits.available(workers)
        for (name in ranking?.order(available) ?: available) {
            if (!net.active) return null
            if (deadline <= elapsedMs()) return null
            val started = elapsedMs()
            val link = net.workerPreference.worker(attempt = dial@{ tls, failed ->
                val remaining = deadline - elapsedMs()
                if (remaining <= 0L || !net.active) return@dial null
                val url = HttpUrl.Builder().scheme(if (tls) "https" else "http")
                    .host(name).addPathSegment("apiws")
                    .addQueryParameter("dst", dst).addQueryParameter("dc", dc.toString()).build()
                net.dial(url.toString(), minOf(remaining, 4_000L), failed = failed)
            }) {
                limits.failed(name, it.status)
                if (!warming) log("DC$dc · Worker: ${it.status?.let { code -> "HTTP $code" } ?: webSocketFailure(it.error)}")
            }
            ranking?.record(name, link?.let { elapsedMs() - started })
            if (link != null) return link
        }
        return null
    }

    suspend fun fallback(dc: Int, media: Boolean, h2: H2Pool): Closeable? {
        val net = network ?: return null
        if (target != null || !options.fallbackCfproxy || options.forceTestDc) return null
        if (!options.autopilot) return openFallback(net, dc, media, h2)
        val health = net.cfHealth.getOrPut("$dc:$media") { CfHealth() }
        if (!health.begin()) return null
        var success: Boolean? = null
        try {
            return openFallback(net, dc, media, h2).also { success = it != null }
        } finally {
            health.finish(success)?.let { if (net.active) log("Автопилот · DC$dc · CFProxy · $it") }
        }
    }

    private suspend fun openFallback(net: Network, dc: Int, media: Boolean, h2: H2Pool): Closeable? {
        if (!media || !options.h2Media || !net.preference.tlsFirst()) return cloudflare(net, dc)
        suspend fun http2(): H2Channel? {
            if (!net.active) return null
            return h2.open(dc, net.balancer.candidates(dc, domains()))
        }
        val winner = if (options.autopilot) {
            val pilot = net.pilots.getOrPut("media:$dc") { Autopilot() }
            pilot.media(::http2, { beforePlain -> cloudflare(net, dc, beforePlain) }) { ws, ms ->
                val type = if (ws) "WebSocket" else "HTTP/2"
                if (net.active) log("Автопилот · DC$dc · медиа CFProxy · $type · $ms мс")
            }
        } else http2() ?: cloudflare(net, dc)
        if (winner is H2Channel) net.balancer.remember(dc, winner.domain)
        return winner
    }

    private suspend fun cloudflare(net: Network, dc: Int, beforePlain: suspend () -> Unit = {}): WsLink? {
        val timeouts = longArrayOf(3_000, 3_000, 5_000, 5_000, 10_000)
        val deadline = elapsedMs() + 12_000
        val names = domains()
        fun candidates(tls: Boolean, balancer: Balancer): Iterator<String> {
            val available = balancer.candidates(dc, names)
            return (net.ranking("cf:$dc:$tls")?.order(available) ?: available).iterator()
        }
        val secure = candidates(true, net.balancer)
        val plain = candidates(false, net.plainBalancer)
        val first = net.preference.initialTls(names.size == 1, secure.hasNext(), plain.hasNext())
        var timeoutCount = 0
        while (timeoutCount < timeouts.size) {
            val tls = net.preference.tls(first, timeoutCount)
            if (!tls) beforePlain()
            val candidates = if (tls) secure else plain
            if (!candidates.hasNext()) break
            val name = candidates.next()
            val balancer = if (tls) net.balancer else net.plainBalancer
            val remaining = deadline - elapsedMs()
            if (!net.active || remaining <= 0) break
            if (!balancer.acquire(name)) continue
            var timedOut = false
            try {
                val url = HttpUrl.Builder().scheme(if (tls) "https" else "http")
                    .host("kws$dc.$name").addPathSegment("apiws").build()
                val started = elapsedMs()
                val link = net.dial(url.toString(), minOf(remaining, timeouts[timeoutCount])) {
                    timedOut = it.error is SocketTimeoutException
                    if (timedOut) timeoutCount++
                    log("DC$dc · CF WebSocket: ${webSocketFailure(it.error)}")
                }
                net.ranking("cf:$dc:$tls")?.record(name, link?.let { elapsedMs() - started })
                if (link != null) {
                    net.preference.success(tls)
                    balancer.remember(dc, name)
                    metric(if (tls) "cf_tls" else "cf_plain")
                    if (!tls) log("DC$dc · CF WebSocket без внешнего TLS")
                    return link
                }
            } finally {
                balancer.finish(name, timedOut)
            }
        }
        return null
    }

    @Synchronized fun reset(online: Boolean) {
        val previous = network ?: return
        network = Network()
        previous.close()
        limits.networkChanged()
        http.connectionPool.evictAll()
        if (online) warmup()
    }

    @Synchronized override fun close() {
        val previous = network ?: return
        network = null
        previous.close()
        http.connectionPool.evictAll()
    }
}
