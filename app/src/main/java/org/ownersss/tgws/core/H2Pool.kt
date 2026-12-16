package org.ownersss.tgws.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun h2Now() = System.nanoTime() / 1_000_000L

/** ALPN, stream multiplexing, WINDOW_UPDATE, RST_STREAM and GOAWAY are handled by OkHttp. */
internal class H2Pool(
    private val log: (String) -> Unit,
    private val metric: (String) -> Unit = {},
    builder: OkHttpClient.Builder = OkHttpClient.Builder(),
    private val endpoint: (String) -> HttpUrl = { "https://$it/api".toHttpUrl() }
) : Closeable {
    private val lanes = mutableMapOf<String, H2Lane>()
    private val retry = mutableMapOf<Int, Long>()
    private var closed = false
    private var generation = 0L
    private val client = builder
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 64 })
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(8, TimeUnit.SECONDS).callTimeout(65, TimeUnit.SECONDS)
        .readTimeout(65, TimeUnit.SECONDS).writeTimeout(65, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).followRedirects(false)
        .addNetworkInterceptor { chain ->
            if (chain.connection()?.protocol() != Protocol.HTTP_2 || !chain.request().isHttps)
                throw IOException("HTTP/2 over TLS required")
            chain.proceed(chain.request())
        }
        .eventListener(object : EventListener() {
            override fun connectEnd(call: Call, address: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
                if (protocol == Protocol.HTTP_2) metric("h2_connections")
            }
            override fun requestBodyEnd(call: Call, byteCount: Long) {
                call.request().tag(H2Flight::class.java)?.sent = h2Now()
            }
            override fun responseHeadersEnd(call: Call, response: Response) {
                call.request().tag(H2Flight::class.java)?.receiving = true
            }
        }).build()

    suspend fun open(dc: Int, domains: List<String>): H2Channel? {
        if (domains.isEmpty() || (dc !in 1..5 && dc != 203)) return null
        val epoch = synchronized(this) {
            if (closed || (retry[dc] ?: Long.MIN_VALUE) > h2Now()) return null
            generation
        }
        val channel = withTimeoutOrNull(8_000) {
            for (domain in domains) {
                currentCoroutineContext().ensureActive()
                val host = "kws$dc.$domain"
                val url = try { endpoint(host) } catch (_: IllegalArgumentException) { continue }
                if (!url.isHttps) continue
                val lane = synchronized(this@H2Pool) {
                    if (closed || generation != epoch) return@withTimeoutOrNull null
                    lanes.getOrPut(host) { H2Lane(client, url, domain, metric, log) }
                }
                lane.open()?.let { return@withTimeoutOrNull it }
            }
            null
        }
        if (channel == null) synchronized(this) {
            if (generation == epoch) retry[dc] = h2Now() + 30_000
        }
        return channel
    }

    @Synchronized fun reset() {
        generation++
        retry.clear()
        lanes.values.forEach { it.close() }
        lanes.clear()
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    @Synchronized override fun close() {
        closed = true
        reset()
    }
}

internal class H2TransportError(val code: Int) : IOException()
internal class H2Full : IOException()

internal class H2Lane(
    private val client: OkHttpClient,
    private val url: HttpUrl,
    val domain: String,
    val metric: (String) -> Unit,
    val log: (String) -> Unit
) : Closeable {
    private val setup = Mutex()
    private val channels = mutableSetOf<H2Channel>()
    private var ready = false
    @Volatile private var closed = false
    @Volatile private var retryAt = Long.MIN_VALUE
    val slots = H2Slots()
    val replies = H2Budget(32 * 1024 * 1024)

    private fun request() = Request.Builder().url(url).header("Accept-Encoding", "identity")

    suspend fun open(): H2Channel? = setup.withLock {
        if (closed || retryAt > h2Now()) return null
        if (!ready || retryAt != Long.MIN_VALUE) {
            try {
                call(request().head().build()) { response ->
                    if (!response.isSuccessful && response.code !in listOf(405, 501))
                        throw IOException("Preflight failed")
                }
                ready = true
                retryAt = Long.MIN_VALUE
            } catch (e: IOException) {
                fail()
                return null
            }
        }
        synchronized(this) {
            if (closed) null else H2Channel(this).also { channels.add(it) }
        }
    }

    private fun fail() {
        if (closed) return
        retryAt = h2Now() + 30_000
        metric("h2_errors")
        log("HTTP/2 · маршрут временно недоступен")
    }

    private suspend fun <T> call(request: Request, process: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val value = response.use {
                            if (it.protocol != Protocol.HTTP_2) throw IOException("HTTP/2 required")
                            process(it)
                        }
                        continuation.resume(value)
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }

    suspend fun post(flight: H2Flight, body: RequestBody): ByteArray {
        if (closed) throw CancellationException("Lane closed")
        val request = request().post(body).tag(H2Flight::class.java, flight).build()
        metric("h2_requests")
        try {
            return call(request, ::readReply)
        } catch (e: H2TransportError) {
            metric("h2_errors")
            throw e
        } catch (e: H2Full) {
            throw e
        } catch (e: IOException) {
            fail()
            throw e
        }
    }

    internal fun readReply(response: Response): ByteArray {
        when (response.code) {
            403, 404, 429, 444 -> throw H2TransportError(-response.code)
            200 -> Unit
            else -> throw IOException("HTTP error")
        }
        if (response.header("Content-Type").orEmpty().contains("text/html", true) ||
            !response.header("Content-Encoding", "identity").equals("identity", true))
            throw IOException("Unexpected HTTP body")
        val declared = response.header("Content-Length")?.let {
            it.toIntOrNull()?.takeIf { n -> n in 0..H2Frames.MAX_PACKET } ?: throw IOException("Bad length")
        }
        val source = response.body?.source() ?: throw IOException("Missing response")
        val buffer = Buffer()
        var buffered = 0
        try {
            while (true) {
                val n = source.read(buffer, 8192L)
                if (n == -1L) break
                if (buffer.size > H2Frames.MAX_PACKET) throw IOException("Oversized MTProto frame")
                if (!replies.take(n.toInt())) throw H2Full()
                buffered += n.toInt()
            }
            if ((declared != null && buffered != declared) || buffered % 4 != 0)
                throw IOException("Invalid MTProto frame")
            if (buffered == 4) {
                val code = buffer.peek().readIntLe()
                if (code < 0) throw H2TransportError(code)
            }
            return buffer.readByteArray()
        } finally {
            replies.release(buffered)
        }
    }

    @Synchronized fun remove(channel: H2Channel) { channels.remove(channel) }
    override fun close() {
        val active = synchronized(this) {
            closed = true
            channels.toList().also { channels.clear() }
        }
        active.forEach { it.close() }
    }
}
