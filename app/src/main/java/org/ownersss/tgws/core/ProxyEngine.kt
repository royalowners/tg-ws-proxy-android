package org.ownersss.tgws.core

import kotlinx.coroutines.*
import okio.ByteString.Companion.decodeHex
import okio.buffer
import okio.sink
import okio.source
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit.SECONDS
import javax.net.ssl.SSLException
import kotlin.math.abs

private const val MAX_CLIENTS = 32
private val bridgeIo = Dispatchers.IO.limitedParallelism(2 * MAX_CLIENTS + 1)

internal fun webSocketFailure(cause: Throwable): String = when (cause) {
    is UnknownHostException -> "ошибка DNS"
    is SocketTimeoutException -> "истекло время ожидания"
    is SSLException -> "ошибка TLS"
    is java.net.ConnectException -> "не удалось установить соединение"
    is java.net.ProtocolException -> "сервер отклонил протокол"
    else -> "соединение прервано"
}

class ProxyEngine internal constructor(
    private val port: Int, secret: String,
    private val log: (String) -> Unit, private val traffic: (Long, Long) -> Unit,
    private val config: EngineConfig,
    private val target: ((String) -> String)?
) {
    constructor(port: Int, secret: String, log: (String) -> Unit, traffic: (Long, Long) -> Unit) :
        this(port, secret, log, traffic, EngineConfig(), null)
    constructor(port: Int, secret: String, log: (String) -> Unit, traffic: (Long, Long) -> Unit,
                config: EngineConfig) : this(port, secret, log, traffic, config, null)

    internal constructor(port: Int, secret: String, log: (String) -> Unit, traffic: (Long, Long) -> Unit,
                         target: (String) -> String) :
        this(port, secret, log, traffic, EngineConfig(poolSize = 0, fallbackCfproxy = false), target)

    private val key = secret.decodeHex().toByteArray().also { require(it.size == 16) }
    private val stats = EngineStats()
    @Volatile private var running: Run? = null
    @Volatile var onFailure: (() -> Unit)? = null

    fun statistics(): Map<String, Long> = stats.snapshot()
    fun isListening(): Boolean = running?.let { !it.server.isClosed && it.acceptJob.isActive } == true

    // A restart creates a new generation. A late cancellation must never close
    // a socket or release a connection limit belonging to a later generation.
    private inner class Run(val server: ServerSocket, online: Boolean) : Closeable {
        var waiting = if (online) null else CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + bridgeIo)
        val directory = DomainDirectory(config, log)
        val routes = WsRoutes(config, scope, log, directory::domains, stats::count, target)
        val h2 = H2Pool(log, stats::count)
        var tcpGate = TcpBackoff()
        val clients = mutableSetOf<Session>()
        val acceptJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                while (isActive) {
                    val socket = server.accept()
                    synchronized(this@ProxyEngine) {
                        if (running !== this@Run || clients.size >= MAX_CLIENTS) {
                            socket.close()
                            stats.count("rejected")
                        } else {
                            val session = Session(socket, this@Run, tcpGate, waiting)
                            clients.add(session)
                            stats.count("total")
                            stats.count("active")
                            session.job.invokeOnCompletion {
                                stats.add("active", -1)
                                synchronized(this@ProxyEngine) { clients.remove(session) }
                            }
                            session.job.start()
                        }
                    }
                }
            } catch (_: IOException) {
                val failed = synchronized(this@ProxyEngine) {
                    if (running !== this@Run) false else {
                        stop()
                        true
                    }
                }
                if (failed) onFailure?.invoke()
            }
        }

        fun begin() {
            acceptJob.start()
            directory.start(scope)
            if (waiting == null) routes.warmup()
            if (config.disableSecure) log("CF · Явно включён режим без TLS")
            scope.launch(Dispatchers.IO) {
                while (isActive) {
                    delay(60_000)
                    if (config.verbose) {
                        stats.summary().forEach(log)
                        synchronized(this@ProxyEngine) { clients.toList() }.forEach { it.trace?.report() }
                    }
                }
            }
        }

        fun disconnect() {
            clients.toList().forEach { it.close() }
            clients.clear()
            tcpGate = TcpBackoff()
        }

        override fun close() {
            runCatching { server.close() }
            scope.cancel()
            disconnect()
            routes.close()
            h2.close()
            directory.close()
        }
    }

    suspend fun start(online: Boolean = true) = withContext(Dispatchers.IO) {
        synchronized(this@ProxyEngine) {
            ensureActive()
            check(running == null)
            require(port in 1..65535)
            val server = ServerSocket()
            try {
                server.reuseAddress = true
                server.bind(InetSocketAddress("127.0.0.1", port))
                val instance = Run(server, online)
                running = instance
                instance.begin()
            } catch (e: Exception) {
                stop()
                server.close()
                throw e
            }
        }
    }

    @Synchronized fun networkChanged(online: Boolean = true) {
        running?.apply {
            // Clients arriving during a gap wait for the new route. They have
            // no upstream yet, so only disconnect clients of the previous route.
            if (waiting == null) disconnect()
            h2.reset()
            routes.reset(online)
            if (online) {
                waiting?.complete(Unit)
                waiting = null
            } else if (waiting == null) {
                waiting = CompletableDeferred()
            }
        }
    }

    @Synchronized fun stop() {
        val previous = running ?: return
        running = null
        previous.close()
    }

    private fun Socket.configure(kb: Int) {
        tcpNoDelay = true
        keepAlive = true
        setBuffers(kb)
    }

    private fun Socket.setBuffers(kb: Int) {
        sendBufferSize = kb * 1024
        receiveBufferSize = kb * 1024
    }

    private inner class Session(
        private val socket: Socket,
        private val owner: Run,
        private val gate: TcpBackoff,
        private val resumeNetwork: Deferred<Unit>?
    ) : Closeable {
        private var upstream: Closeable? = null
        private lateinit var local: LocalStream
        private lateinit var transport: Transport
        private val id get() = abs(transport.dc)
        @Volatile var trace: SessionTrace? = null

        val job: Job = owner.scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (resumeNetwork != null) {
                    withTimeout(10_000) { resumeNetwork.await() }
                }
                bridge()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!socket.isClosed && e !is java.io.EOFException) {
                    stats.count("errors")
                    if (config.verbose) log("Сеанс прерван · ${e.javaClass.simpleName}")
                }
            } finally {
                trace?.report()
                close()
            }
        }

        override fun close() {
            val channel = synchronized(this) {
                if (socket.isClosed && upstream == null) return
                runCatching { socket.close() }
                upstream.also { upstream = null }
            }
            job.cancel()
            runCatching { channel?.close() }
        }

        @Synchronized private fun claim(channel: Closeable): Boolean {
            if (socket.isClosed || !job.isActive) {
                channel.close()
                return false
            }
            upstream = channel
            return true
        }

        private var connectingSince = 0L
        private var firstResponse = true
        private var bufferTrial: BufferTuner.Trial? = null
        private var bufferKb = config.bufferKb

        private fun connected(name: String) {
            log("DC$id · $name · подключение ${elapsedMs() - connectingSince} мс")
        }

        private fun record(up: Long, down: Long) {
            if (down > 0 && firstResponse) {
                firstResponse = false
                log("DC$id · первый ответ через ${elapsedMs() - connectingSince} мс от начала подключения")
            }
            if (up > 0) stats.add("bytes_up", up)
            if (down > 0) {
                stats.add("bytes_down", down)
                bufferTrial?.receive(down)?.let { kb ->
                    try {
                        socket.setBuffers(kb)
                        (upstream as? Socket)?.setBuffers(kb)
                    } catch (_: IOException) {
                        // Socket tuning must never interrupt an active transfer.
                        bufferTrial = null
                    }
                }
            }
            trace?.record(up, down)
            traffic(up, down)
        }

        private suspend fun bridge() {
            owner.routes.bufferTuner()?.let { tuner ->
                bufferKb = tuner.size
                bufferTrial = tuner.Trial()
            }
            socket.configure(bufferKb)
            socket.soTimeout = 10_000
            try {
                val source = socket.source().buffer()
                if (config.proxyProtocol) readProxyHeader(source)
                val sink = socket.sink().buffer()
                sink.timeout().timeout(30, SECONDS)
                local = LocalStream(source, sink, key, replayCache)
                transport = Transport(local.read(64), key)
            } catch (e: Exception) {
                if (!socket.isClosed) {
                    stats.count("bad")
                    log(when (e) {
                        is SecretMismatch -> "Неверный секрет. Обновите ссылку в Telegram"
                        is ExpiredHello -> "Запрос устарел. Проверьте время на устройстве"
                        is ReplayedHello -> "Повторный запрос отклонён"
                        is SocketTimeoutException -> "Клиент не завершил подключение вовремя"
                        is java.io.EOFException -> "Клиент прервал подключение"
                        else -> "Неизвестный формат подключения. Проверьте ссылку в Telegram"
                    })
                }
                return
            }
            socket.soTimeout = 0
            val media = transport.dc < 0
            val test = transport.test || config.forceTestDc
            val address = (if (test) DC_TEST_IPS else DC_DEFAULT_IPS)[id] ?: return
            val routes = owner.routes
            if (config.verbose) trace = SessionTrace(log, "DC$id" + if (media) " · медиа" else "")
            connectingSince = elapsedMs()
            if (useWs(routes.primary(id, media, test), "WebSocket", "ws")) return
            if (target != null) return // Test endpoints never fall through to the public network.
            currentCoroutineContext().ensureActive()
            if (config.effectiveWorkerDomains.isNotEmpty()) {
                val worker = routes.worker(id, address, test)
                val label = if (worker?.secure == false) "Worker без внешнего TLS" else "Worker"
                if (useWs(worker, label, "worker")) return
            }
            if (config.fallbackCfproxy && !test) {
                currentCoroutineContext().ensureActive()
                when (val channel = routes.fallback(id, media, owner.h2)) {
                    is H2Channel -> {
                        if (!claim(channel)) return
                        stats.count("h2")
                        connected("HTTP/2")
                        channel.bridge(local, transport, ::record, ::close)
                        return
                    }
                    is WsLink -> if (useWs(channel, "CF WebSocket", "cf")) return
                }
            }
            currentCoroutineContext().ensureActive()
            direct(address)
        }

        private suspend fun useWs(remote: WsLink?, name: String, counter: String): Boolean {
            if (remote == null) return false
            if (!claim(remote)) return true
            if (!remote.attach(::receive, ::close) || !remote.send(transport.relay)) {
                remote.close()
                return socket.isClosed
            }
            stats.count(counter)
            connected(name)
            while (!socket.isClosed) {
                val packet = transport.upstream(local)
                trace?.input()
                val start = elapsedMs()
                while (remote.queueSize() > 512 * 1024 && !socket.isClosed) delay(15)
                check(remote.send(packet))
                trace?.writeTime(elapsedMs() - start)
                record(packet.size.toLong(), 0)
            }
            return true
        }

        private fun receive(bytes: ByteArray) {
            if (bytes.isEmpty()) return
            val start = elapsedMs()
            local.write(transport.downstream(bytes))
            trace?.writeTime(elapsedMs() - start)
            record(0, bytes.size.toLong())
        }

        private suspend fun direct(address: String) = coroutineScope {
            if (!gate.begin(address)) {
                stats.count("tcp_deferred")
                if (config.verbose) log("DC$id · TCP временно отложен")
                return@coroutineScope
            }
            val remote = Socket()
            if (!claim(remote)) {
                gate.success(address)
                return@coroutineScope
            }
            val output = try {
                remote.configure(bufferKb)
                remote.connect(InetSocketAddress(address, 443), 5000)
                remote.sink().buffer().apply {
                    timeout().timeout(30, SECONDS)
                    write(transport.relay).flush()
                }
            } catch (e: IOException) {
                if (socket.isClosed) gate.success(address)
                else log("DC$id · Нет соединения. Повтор TCP через ${gate.failure(address)} с")
                return@coroutineScope
            }
            gate.success(address)
            stats.count("tcp")
            connected("TCP")
            launch {
                try {
                    val input = remote.getInputStream()
                    val buffer = ByteArray(minOf(bufferKb * 1024, 65536))
                    while (isActive) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        receive(buffer.copyOf(n))
                    }
                } finally {
                    close()
                }
            }
            try {
                while (isActive) {
                    val packet = transport.upstream(local)
                    trace?.input()
                    output.write(packet).flush()
                    record(packet.size.toLong(), 0)
                }
            } finally {
                close()
            }
        }
    }
}
