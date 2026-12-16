package org.ownersss.tgws.core

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class H2TransportTest {
    @Test fun packetHeadersQuickAckAndPadding() {
        val payload = ByteArray(512) { 3 }
        val abbreviated = Buffer().writeByte(0xff).write(byteArrayOf(-128, 0, 0)).write(payload)
        val intermediate = Buffer().writeIntLe(Int.MIN_VALUE or payload.size).write(payload)
        assertArrayEquals(payload, H2Frames.read(0xef) { abbreviated.readByteArray(it.toLong()) })
        assertArrayEquals(payload, H2Frames.read(0xee) { intermediate.readByteArray(it.toLong()) })
        assertArrayEquals(byteArrayOf(127, -128, 0, 0) + payload, H2Frames.encode(0xef, payload))
        val plain = Buffer().writeLong(0).writeLong(1).writeIntLe(4).writeInt(9).readByteArray()
        val encrypted = ByteArray(40) { 7 }
        for ((bytes, maxPadding) in listOf(plain to 256, encrypted to 15)) {
            for (padding in 0..maxPadding) {
                val frame = Buffer().writeIntLe(bytes.size + padding).write(bytes).write(ByteArray(padding))
                assertArrayEquals(bytes, H2Frames.read(0xdd) { frame.readByteArray(it.toLong()) })
                assertTrue(frame.exhausted())
            }
        }
        val reply = Buffer().write(H2Frames.encode(0xdd, encrypted))
        assertEquals(reply.readIntLe(), reply.size.toInt())
        assertArrayEquals(encrypted, reply.readByteArray(40))
        assertTrue(reply.size in 0..3L)
    }

    @Test fun oversizedOrMisalignedFramesAreRejected() {
        val header = Buffer().writeIntLe(H2Frames.MAX_PACKET + 257)
        assertThrows(IllegalArgumentException::class.java) {
            H2Frames.read(0xdd) { header.readByteArray(it.toLong()) }
        }
        assertThrows(IllegalArgumentException::class.java) { H2Frames.encode(0xee, ByteArray(5)) }
        val bad = Buffer().writeIntLe(24).write(ByteArray(24))
        assertThrows(IllegalArgumentException::class.java) {
            H2Frames.read(0xdd) { bad.readByteArray(it.toLong()) }
        }
        val budget = H2Budget(8192)
        assertTrue(budget.take(8192))
        assertFalse(budget.take(1))
        budget.release(8192)
        assertEquals(0, budget.used)
    }

    private fun tlsTest(
        h2: Boolean = true,
        block: suspend (MockWebServer, H2Pool) -> Unit
    ) = runBlocking {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1").addSubjectAlternativeName("::1").build()
        val serverKeys = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val builder = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
        val server = MockWebServer()
        if (!h2) server.protocols = listOf(Protocol.HTTP_1_1)
        server.useHttps(serverKeys.sslSocketFactory(), false)
        server.start()
        val pool = H2Pool({}, builder = builder, endpoint = { server.url("/api") })
        try {
            withTimeout(12_000) { block(server, pool) }
        } finally {
            pool.close()
            server.shutdown()
        }
    }

    private val hosts = listOf("example.test")
    private val traffic: (Long, Long) -> Unit = { _, _ -> }
    private fun response(value: Int) = MockResponse().setBody(Buffer().writeIntLe(value))

    @Test fun concurrentChannelsShareTlsConnectionAndKeepResponsesSeparate() = tlsTest { server, pool ->
        server.enqueue(MockResponse().setResponseCode(405))
        server.enqueue(response(123).setBodyDelay(300, TimeUnit.MILLISECONDS))
        server.enqueue(response(456))
        val a = requireNotNull(pool.open(2, hosts))
        val b = requireNotNull(pool.open(2, hosts))
        assertEquals("HEAD", server.takeRequest(2, TimeUnit.SECONDS)?.method)
        val first = ByteArray(40) { 1 }
        a.send(first, traffic)
        val post = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("POST", post.method)
        assertEquals("/api", post.path)
        assertEquals(1, post.sequenceNumber)
        assertArrayEquals(first, post.body.readByteArray())
        b.send(ByteArray(40) { 2 }, traffic)
        b.receive { assertEquals(456, Buffer().write(it).readIntLe()) }
        assertEquals(2, server.takeRequest(2, TimeUnit.SECONDS)?.sequenceNumber)
        b.close()
        a.receive { assertEquals(123, Buffer().write(it).readIntLe()) }
        pool.reset()
        assertTrue(runCatching { a.send(first, traffic) }.isFailure)
    }

    @Test fun preflightRejectsHttp1() = tlsTest(h2 = false) { _, pool ->
        assertNull(pool.open(2, hosts))
    }

    @Test fun transportErrorsRemainNativeAndInvalidPayloadCoolsDomain() = tlsTest { server, pool ->
        server.enqueue(MockResponse().setResponseCode(501))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(response(-404))
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("oops"))
        for (code in listOf(-429, -404)) {
            val channel = requireNotNull(pool.open(4, hosts))
            channel.send(ByteArray(24), traffic)
            val failure = runCatching { channel.receive { fail("Unexpected reply") } }.exceptionOrNull()
            assertEquals(code, (failure as H2TransportError).code)
            channel.close()
        }
        val channel = requireNotNull(pool.open(4, hosts))
        channel.send(ByteArray(24), traffic)
        val failure = runCatching { channel.receive { fail("HTML passed as data") } }.exceptionOrNull()
        assertTrue(failure is IOException)
        channel.close()
        assertNull(pool.open(4, hosts))
    }
}
