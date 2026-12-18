package org.ownersss.tgws.core

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import okio.ByteString.Companion.decodeHex
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.net.InetAddress
import java.io.DataInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher

class ProxyEngineTest {
    private val secret = "112233445566778899aabbccddeeff00"
    private val key = secret.decodeHex().toByteArray()

    @Test fun bindFailureRecoveryAndStop() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val busy = ServerSocket(0, 1, loopback)
        val port = busy.localPort
        val engine = ProxyEngine(port, secret, {}, { _, _ -> }, EngineConfig(poolSize = 0, fallbackCfproxy = false))
        try {
            busy.use { assertTrue(runCatching { engine.start() }.isFailure) }
            repeat(2) {
                engine.start()
                Socket(loopback, port).use { client ->
                    client.soTimeout = 3000
                    client.getOutputStream().write(ByteArray(64))
                    assertEquals(-1, client.getInputStream().read())
                }
                engine.stop()
            }
        } finally {
            engine.stop()
        }
    }

    @Test fun networkChangesReleasePartialHandshakesAndAllowImmediateRestart() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val engine = ProxyEngine(port, secret, {}, { _, _ -> }, EngineConfig(poolSize = 0, fallbackCfproxy = false))
        try {
            repeat(2) {
                engine.start()
                repeat(3) { round ->
                    Socket(loopback, port).use { client ->
                        client.soTimeout = 3000
                        client.getOutputStream().write(TestClient(secret).hello(System.currentTimeMillis() / 1000))
                        // Wait for the reply, then leave the server blocked on the 64-byte init.
                        val source = DataInputStream(client.getInputStream())
                        for (type in listOf(22, 20, 23)) {
                            assertEquals(type, source.readUnsignedByte())
                            assertEquals(0x0303, source.readUnsignedShort())
                            source.readFully(ByteArray(source.readUnsignedShort()))
                        }
                        if (round == 2) engine.stop() else engine.networkChanged()
                        assertEquals(-1, source.read())
                    }
                }
            }
        } finally {
            engine.stop()
        }
    }

    @Test fun authenticatedRecords() {
        val now = System.currentTimeMillis() / 1000
        val hello = TestClient(secret).hello(now)
        assertThrows(ExpiredHello::class.java) { reply(hello, key, now + 121) }
        assertThrows(SecretMismatch::class.java) { reply(hello, ByteArray(16), now) }
        val sink = Buffer()
        val local = LocalStream(
            Buffer().write(hello).write("140303000101170303000201021703030003030405".decodeHex()),
            sink, key
        )
        val response = sink.readByteArray()
        assertArrayEquals(hello.copyOfRange(44, 76), response.copyOfRange(44, 76))
        val signature = response.copyOfRange(11, 43)
        response.fill(0, 11, 43)
        assertArrayEquals(signature, mac(key, hello.copyOfRange(11, 43) + response))
        assertArrayEquals(byteArrayOf(1, 2, 3), local.read(3))
        assertArrayEquals(byteArrayOf(4, 5), local.read(2))
        local.write(ByteArray(16385))
        assertEquals(16395L, sink.size)
    }

    @Test fun authenticatedHelloWithoutSessionId() {
        val now = System.currentTimeMillis() / 1000
        val hello = TestClient(secret).hello(now).apply {
            fill(0, 11, 44)
            val signature = mac(key, this)
            val stamp = Buffer().write(signature, 28, 4).readIntLe() xor now.toInt()
            Buffer().writeIntLe(stamp).readByteArray().copyInto(signature, 28)
            signature.copyInto(this, 11)
        }
        val answer = reply(hello, key, now)
        assertEquals(32, answer[43].toInt())
        assertArrayEquals(ByteArray(32), answer.copyOfRange(44, 76))
        hello[11] = (hello[11].toInt() xor 1).toByte()
        assertThrows(SecretMismatch::class.java) { reply(hello, key, now) }
    }

    @Test fun websocketErrorsDoNotExposeExceptionDetails() {
        assertEquals("ошибка DNS", webSocketFailure(java.net.UnknownHostException(secret)))
        assertEquals("ошибка TLS", webSocketFailure(javax.net.ssl.SSLException(secret)))
        assertEquals("истекло время ожидания", webSocketFailure(java.net.SocketTimeoutException(secret)))
        assertFalse(webSocketFailure(java.io.IOException(secret)).contains(secret))
    }

    @Test fun bidirectionalPackets() {
        for (tag in listOf(0xdd, 0xee, 0xef)) {
            val header = randomInit()
            header.fill(tag.toByte(), 56, 60)
            header[60] = -4
            header[61] = -1
            val encrypt = ctr(header, key)
            encrypt.update(header).copyInto(header, 56, 56)
            val link = Transport(header, key)
            assertEquals(-4, link.dc)
            assertThrows(IllegalArgumentException::class.java) { Transport(header, ByteArray(16)) }
            val decrypt = ctr(link.relay, null)
            assertArrayEquals(
                byteArrayOf(tag.toByte(), tag.toByte(), tag.toByte(), tag.toByte(), -4, -1),
                decrypt.update(link.relay).copyOfRange(56, 62)
            )
            val msg = Buffer().apply {
                if (tag == 0xef) writeByte(0x82) else writeIntLe(Int.MIN_VALUE or 8)
            }.writeLong(42).readByteArray()
            val source = Buffer().write(encrypt.update(msg + msg))
            val local = LocalStream(source, Buffer(), key)
            repeat(2) { assertArrayEquals(msg, decrypt.update(link.upstream(local))) }
            val fromDc = ctr(link.relay, null, true)
            val toClient = ctr(header, key, true)
            repeat(2) { assertArrayEquals(msg, toClient.update(link.downstream(fromDc.update(msg)))) }
        }
    }

    private fun relayResponse(echo: ByteArray, observed: Buffer = Buffer(), frames: Int = 1) =
        MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            var input: Cipher? = null
            lateinit var output: Cipher
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                if (input == null) {
                    input = ctr(data, null)
                    observed.write(input!!.update(data), 56, 6)
                    output = ctr(data, null, true)
                } else {
                    observed.write(input!!.update(data))
                    repeat(frames) { i ->
                        if (i > 0) Thread.sleep(140)
                        if (!webSocket.send(output.update(echo).toByteString())) return
                    }
                }
            }
        })

    @Test fun pilotCompletesBufferTrialDuringContinuousWebSocketTransfer() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val frame = Buffer().writeIntLe(49152).write(ByteArray(49152) { 7 }).readByteArray()
        val selected = CountDownLatch(1)
        val config = EngineConfig(autopilot = true, poolSize = 0, fallbackCfproxy = false)
        MockWebServer().use { server ->
            server.enqueue(relayResponse(frame, frames = 25))
            server.start(loopback, 0)
            val proxy = ProxyEngine(port, secret, {
                if (it.contains("выбран буфер")) selected.countDown()
            }, { _, _ -> }, config) { "ws://127.0.0.1:${server.port}/apiws" }
            try {
                proxy.start()
                Socket(loopback, port).use { socket ->
                    socket.soTimeout = 8_000
                    val input = DataInputStream(socket.getInputStream())
                    val request = Buffer().writeIntLe(8).writeLong(42).readByteArray()
                    assertArrayEquals(frame, TestClient(secret, framed = false).exchange(socket, input, request))
                    repeat(24) { input.readFully(ByteArray(frame.size)) }
                    assertTrue(selected.await(1, TimeUnit.SECONDS))
                }
                assertEquals(1, server.requestCount)
            } finally {
                proxy.stop()
            }
        }
    }

    @Test fun switchDdToEeAndBackWithoutRestart() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val server = MockWebServer()
        server.start(loopback, 0)
        val proxy = ProxyEngine(port, secret, {}, { _, _ -> }) { "ws://127.0.0.1:${server.port}/apiws" }
        try {
            proxy.start()
            for ((index, framed) in listOf(false, true, false).withIndex()) {
                val payload = Buffer().writeIntLe(8).writeLong(index.toLong()).readByteArray()
                val observed = Buffer()
                server.enqueue(relayResponse(payload, observed))
                Socket(loopback, port).use { client ->
                    client.soTimeout = 5000
                    val source = DataInputStream(client.getInputStream())
                    val reply = TestClient(secret, framed = framed).exchange(client, source, payload)
                    assertArrayEquals(payload, reply)
                    assertEquals("dddddddd0200".decodeHex(), observed.readByteString(6))
                    assertArrayEquals(payload, observed.readByteArray())
                }
            }
            assertEquals(3, server.requestCount)
        } finally {
            proxy.stop()
            server.shutdown()
        }
    }

    @Test fun localClientToWebSocketAndBack() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val sent = AtomicLong()
        val received = AtomicLong()
        val updates = CountDownLatch(2)
        val payload = Buffer().writeIntLe(8).writeLong(42).readByteArray()
        val echo = Buffer().writeIntLe(8).writeLong(12345).readByteArray()
        val observed = Buffer()
        val server = MockWebServer()
        server.enqueue(relayResponse(echo, observed))
        server.start(loopback, 0)
        val proxy = ProxyEngine(port, secret, {}, { up, down ->
            sent.addAndGet(up)
            received.addAndGet(down)
            updates.countDown()
        }, { host ->
            check(host == "kws2.web.telegram.org")
            "ws://127.0.0.1:${server.port}/apiws"
        })
        try {
            proxy.start()
            Socket(loopback, port).use { client ->
                client.soTimeout = 5000
                val source = DataInputStream(client.getInputStream())
                assertArrayEquals(echo, TestClient(secret).exchange(client, source, payload))
                val tag = "dddddddd0200".decodeHex()
                assertTrue(updates.await(2, TimeUnit.SECONDS))
                assertEquals(payload.size.toLong(), sent.get())
                assertEquals(echo.size.toLong(), received.get())
                assertEquals(tag, observed.readByteString(6))
                assertArrayEquals(payload, observed.readByteArray())
                val request = server.takeRequest()
                assertEquals("/apiws", request.path)
                assertEquals("binary", request.getHeader("Sec-WebSocket-Protocol"))
                proxy.networkChanged(false)
                assertEquals(-1, source.read())
            }
            assertTrue(proxy.isListening())
            server.enqueue(relayResponse(echo, Buffer()))
            Socket(loopback, port).use { client ->
                client.soTimeout = 5000
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (proxy.statistics()["total"] != 2L && System.nanoTime() < deadline) delay(5)
                assertEquals(2L, proxy.statistics()["total"])
                proxy.networkChanged(true)
                val source = DataInputStream(client.getInputStream())
                assertArrayEquals(echo, TestClient(secret).exchange(client, source, payload))
            }
        } finally {
            proxy.stop()
            server.shutdown()
        }
    }

    // Only the initial unauthenticated exchange from https://core.telegram.org/mtproto/auth_key.
    @Test fun liveTelegramDc2() = runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("TGWS_LIVE") == "1")
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val sent = AtomicLong()
        val received = AtomicLong()
        val updates = CountDownLatch(2)
        val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val proxy = ProxyEngine(port, secret, { logs.add(it); println(it) }) { up, down ->
            sent.addAndGet(up)
            received.addAndGet(down)
            updates.countDown()
        }
        try {
            proxy.start()
            Socket(loopback, port).use { client ->
                client.soTimeout = 20000
                
                val size = TestClient(secret).probe(client)
                assertTrue(updates.await(2, TimeUnit.SECONDS))
                assertEquals(47L, sent.get())
                assertEquals(size.toLong(), received.get())
                assertTrue(logs.toString(), logs.any { it.startsWith("DC2 · WebSocket · подключение") })
                println("DC2 resPQ OK, sent=$sent received=$received")
            }
        } finally {
            proxy.stop()
        }
    }
}

