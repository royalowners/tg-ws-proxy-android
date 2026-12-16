package org.ownersss.tgws.core

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal class H2Budget(private val maximum: Int) {
    @Volatile var used = 0
        private set
    @Synchronized fun take(bytes: Int): Boolean {
        require(bytes >= 0)
        if (maximum - used < bytes) return false
        used += bytes
        return true
    }
    @Synchronized fun release(bytes: Int) {
        require(bytes in 0..used)
        used -= bytes
    }
}

internal class H2Flight(
    val owner: H2Channel,
    val size: Int,
    val packet: H2Packet?,
    val replay: Boolean
) {
    @Volatile var sent: Long? = null
    @Volatile var receiving = false
    lateinit var job: Job
    fun waiting(now: Long, duration: Long) =
        !receiving && sent?.let { now - it >= duration } == true && !job.isCompleted
}

internal class H2Packet(val body: ByteArray, val created: Long) {
    var attempts = 0
    var last: Long? = null
    var retired = false
    var lastReply: ByteArray? = null
    fun valid(now: Long) = now - created in 0..30_000L && attempts < 3
}

/** One monitor covers both limits. No coroutine holds a lane slot while waiting for a channel slot. */
internal class H2Slots {
    val pending = mutableSetOf<H2Flight>()
    val revision = MutableStateFlow(0L)

    fun room(owner: H2Channel, size: Int, now: Long, rotate: Boolean): Boolean {
        val own = pending.filter { it.owner === owner }
        val channelFull = own.size >= 8 || own.sumOf { it.size } + size > 8 * 1024 * 1024
        if (!channelFull && pending.size < 64 && pending.sumOf { it.size } + size <= 32 * 1024 * 1024)
            return true
        if (rotate) {
            // New uploads take priority over an idle poll. A body already in flight must finish.
            val candidates = if (channelFull) own else pending
            val victim = candidates.filter { it.waiting(now, 3000) &&
                (it.replay || (it.packet?.valid(now) == true && it.owner.retained(it.packet))) }
                .minWithOrNull(compareBy({ !it.replay }, { it.sent }))
            if (victim != null) {
                if (!victim.replay) victim.packet?.retired = true
                victim.job.cancel()
            }
        }
        return false
    }

    @Synchronized fun release(flight: H2Flight) {
        if (pending.remove(flight)) revision.value++
    }
}

internal class H2Channel(private val lane: H2Lane) : Closeable {
    val domain get() = lane.domain
    private val slots = lane.slots
    private val closed = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val queued = H2Budget(8 * 1024 * 1024)
    private val output = Channel<ByteArray>(16, onUndeliveredElement = ::releaseReply)
    private val history = mutableListOf<H2Packet>()
    private var lastProgress = h2Now()
    private val binary = "application/octet-stream".toMediaType()

    private fun releaseReply(bytes: ByteArray) {
        queued.release(bytes.size)
        lane.replies.release(bytes.size)
    }

    // Only keep encrypted messages for bounded recovery. No replay across auth-key changes.
    internal fun retained(packet: H2Packet) = packet in history
    private fun remember(bytes: ByteArray, now: Long): H2Packet? {
        if (H2Frames.unencrypted(bytes)) return null
        history.firstOrNull()?.let { first ->
            if ((0..7).any { bytes[it] != first.body[it] }) history.clear()
        }
        if (bytes.size > 65536) return null
        history.removeAll { now - it.created > 30_000 }
        history.firstOrNull { it.body.contentEquals(bytes) }?.let { return it }
        while (history.size >= 16 || history.sumOf { it.body.size } + bytes.size > 65536) {
            val victim = history.firstOrNull { old ->
                !old.retired && slots.pending.none { it.packet === old }
            } ?: history.first()
            history.remove(victim)
        }
        return H2Packet(bytes, now).also { history.add(it) }
    }

    internal suspend fun send(bytes: ByteArray, traffic: (Long, Long) -> Unit) {
        withTimeout(65_000) {
            while (true) {
                ensureActive()
                val version = synchronized(slots) {
                    if (closed.get()) throw IOException("Channel closed")
                    val now = h2Now()
                    if (slots.room(this@H2Channel, bytes.size, now, true)) {
                        submit(bytes, remember(bytes, now), false, traffic)
                        return@withTimeout
                    }
                    slots.revision.value
                }
                // Retry periodically as an outstanding request can turn into a stalled poll.
                withTimeoutOrNull(250) { slots.revision.first { it != version } }
            }
        }
    }

    private fun submit(body: ByteArray, packet: H2Packet?, replay: Boolean, traffic: (Long, Long) -> Unit) {
        val flight = H2Flight(this, body.size, packet, replay)
        flight.job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                traffic(body.size.toLong(), 0)
                val response = lane.post(flight, body.toRequestBody(binary))
                synchronized(slots) {
                    if (closed.get() || !isActive) return@launch
                    lastProgress = h2Now()
                    if (response.isEmpty()) return@launch
                    if (packet != null) {
                        val id = response.copyOf(minOf(response.size, 24))
                        if (!id.contentEquals(packet.lastReply)) {
                            packet.attempts = 0
                            packet.lastReply = id
                        }
                    }
                    if (!queued.take(response.size)) throw H2Full()
                    if (!lane.replies.take(response.size)) {
                        queued.release(response.size)
                        throw H2Full()
                    }
                    if (!output.trySend(response).isSuccess) {
                        releaseReply(response)
                        throw H2Full()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) output.close(e)
            }
        }
        slots.pending.add(flight)
        flight.job.invokeOnCompletion { slots.release(flight) }
        flight.job.start()
    }

    private fun recover(traffic: (Long, Long) -> Unit) = synchronized(slots) {
        if (queued.used != 0 || closed.get()) return@synchronized
        val now = h2Now()
        val own = slots.pending.filter { it.owner === this }
        val probes = own.filter { it.replay }
        val due = history.filter { entry ->
            entry.valid(now) && (entry.last?.let { now - it >= 2000 } ?: true) &&
                own.none { it.packet === entry && it.receiving }
        }
        val packet = due.firstOrNull { entry ->
            entry.retired || own.any { it.packet === entry && !it.replay && it.waiting(now, 3000) }
        } ?: history.lastOrNull()?.takeIf {
            it in due && now - lastProgress >= 1000 && own.all { f -> f.packet === it && f.replay }
        } ?: return@synchronized
        val replace = probes.firstOrNull { it.packet === packet }
            ?: probes.firstOrNull().takeIf { probes.size >= 2 }
        if (replace != null) {
            if (replace.waiting(now, 30_000)) replace.job.cancel()
            return@synchronized
        }
        if (!slots.room(this, packet.body.size, now, false)) return@synchronized
        packet.attempts++
        packet.last = now
        submit(packet.body, packet, true, traffic)
    }

    internal suspend fun receive(deliver: (ByteArray) -> Unit) {
        val bytes = output.receive()
        try {
            deliver(bytes)
        } finally {
            synchronized(slots) { lastProgress = h2Now() }
            releaseReply(bytes)
        }
    }

    suspend fun bridge(
        local: LocalStream, transport: Transport, traffic: (Long, Long) -> Unit, disconnect: () -> Unit
    ) = coroutineScope {
        fun write(body: ByteArray) {
            val framed = H2Frames.encode(transport.tag, body)
            local.write(transport.writeClient.update(framed))
            traffic(0, body.size.toLong())
        }
        val upload = launch {
            try {
                while (isActive) {
                    val packet = H2Frames.read(transport.tag) { transport.readClient.update(local.read(it)) }
                    send(packet, traffic)
                }
            } finally {
                output.close()
            }
        }
        val recovery = launch(Dispatchers.Default) {
            while (isActive) {
                delay(250)
                recover(traffic)
            }
        }
        try {
            while (isActive) receive(::write)
        } catch (error: H2TransportError) {
            write(Buffer().writeIntLe(error.code).readByteArray())
        } finally {
            upload.cancel()
            recovery.cancel()
            close()
            disconnect() // unblocks a socket read when the remote end goes away
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        scope.cancel()
        output.cancel()
        synchronized(slots) {
            history.clear()
            slots.revision.value++
        }
        lane.remove(this)
    }
}
