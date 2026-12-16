package org.ownersss.tgws.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.Closeable
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

internal class WsFailure(val status: Int?, val error: Throwable) : IOException(error)

/**
 * A prepared socket may be handed to precisely one session. Never send the
 * per-client init while warming the pool or reuse a socket after attachment.
 */
internal class WsLink : WebSocketListener(), Closeable {
    private val opened = CompletableDeferred<Unit>()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var ended = false
    private var receiver: ((ByteArray) -> Unit)? = null
    private var disconnected: (() -> Unit)? = null
    val ready: Boolean get() = !ended && opened.isCompleted
    val secure: Boolean get() = socket?.request()?.isHttps == true

    suspend fun open(client: OkHttpClient, request: Request, timeout: Long) {
        val dialer = client.newBuilder().connectTimeout(timeout, TimeUnit.MILLISECONDS)
            .readTimeout(timeout, TimeUnit.MILLISECONDS).build()
        synchronized(this) {
            if (ended) throw WsFailure(null, IOException("Closed"))
            socket = dialer.newWebSocket(request, this)
        }
        if (withTimeoutOrNull(timeout) { opened.await() } == null)
            throw WsFailure(null, SocketTimeoutException())
        if (ended) throw WsFailure(null, IOException("Closed"))
    }

    @Synchronized fun attach(receive: (ByteArray) -> Unit, disconnected: () -> Unit): Boolean {
        if (!ready || receiver != null) return false
        receiver = receive
        this.disconnected = disconnected
        return true
    }

    fun queueSize() = socket?.queueSize() ?: 0L
    fun send(packet: ByteArray) = ready && socket?.send(packet.toByteString()) == true

    override fun onOpen(webSocket: WebSocket, response: Response) {
        if (!opened.complete(Unit)) webSocket.cancel()
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        val accept = synchronized(this) { receiver }
        // Unexpected data on an unused socket would corrupt the next CTR stream.
        if (accept == null) return end(true)
        try {
            accept(bytes.toByteArray())
        } catch (_: Exception) {
            end(true)
        }
    }

    override fun onMessage(webSocket: WebSocket, text: String) = end(true)
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = end(true)
    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end(true)
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
        end(true, WsFailure(response?.code, t))

    private fun end(remote: Boolean, failure: WsFailure? = null) {
        val channel: WebSocket?
        val callback: (() -> Unit)?
        synchronized(this) {
            if (ended) return
            ended = true
            channel = socket
            callback = disconnected
            receiver = null
            disconnected = null
            socket = null
        }
        if (!opened.isCompleted) opened.completeExceptionally(failure ?: WsFailure(null, IOException("Closed")))
        channel?.cancel()
        if (remote) callback?.invoke()
    }

    override fun close() = end(false)
}
