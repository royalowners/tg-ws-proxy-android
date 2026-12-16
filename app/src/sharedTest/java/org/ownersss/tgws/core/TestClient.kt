package org.ownersss.tgws.core

import okio.Buffer
import okio.ByteString.Companion.decodeHex
import org.junit.Assert.*
import java.io.DataInputStream
import java.net.Socket

class TestClient(secret: String, private val dc: Int = 2, private val framed: Boolean = true) {
    private val key = secret.decodeHex().toByteArray()
    fun hello(now: Long): ByteArray {
        val hello = Buffer().write("16030101fb010001f70303".decodeHex())
            .write(ByteArray(32)).writeByte(32).write(ByteArray(468).also(java.security.SecureRandom()::nextBytes)).readByteArray()
        val signature = mac(key, hello)
        val stamp = Buffer().write(signature, 28, 4).readIntLe() xor now.toInt()
        Buffer().writeIntLe(stamp).readByteArray().copyInto(signature, 28)
        signature.copyInto(hello, 11)
        return hello
    }

    fun exchange(client: Socket, source: DataInputStream, payload: ByteArray): ByteArray {
        val sink = client.getOutputStream()
        fun record(type: Int): ByteArray {
            assertEquals(type, source.readUnsignedByte())
            assertEquals(0x0303, source.readUnsignedShort())
            return ByteArray(source.readUnsignedShort()).also { source.readFully(it) }
        }
        if (framed) {
            sink.write(hello(System.currentTimeMillis() / 1000))
            record(22)
            record(20)
            record(23)
        }
        val init = randomInit()
        Buffer().writeInt(0xdddddddd.toInt()).writeShortLe(dc).readByteArray().copyInto(init, 56)
        val encrypt = ctr(init, key)
        encrypt.update(init).copyInto(init, 56, 56)
        val stream = Buffer()
        if (framed) stream.write("140303000101170303".decodeHex()).writeShort(64 + payload.size)
        sink.write(stream.write(init).write(encrypt.update(payload)).readByteArray())
        val decrypt = ctr(init, key, true)
        if (framed) return decrypt.update(record(23))
        val header = decrypt.update(ByteArray(4).also(source::readFully))
        val size = Buffer().write(header).readIntLe()
        require(size in 1..65536)
        return header + decrypt.update(ByteArray(size).also(source::readFully))
    }

    fun probe(client: Socket): Int {
        val source = DataInputStream(client.getInputStream())
        val nonce = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val now = System.currentTimeMillis()
        val messageId = ((now / 1000) shl 32) or ((now % 1000) shl 22)
        val payload = Buffer().writeIntLe(43).writeLongLe(0).writeLongLe(messageId)
            .writeIntLe(20).writeIntLe(0xbe7e8ef1.toInt()).write(nonce)
            .write(byteArrayOf(3, 5, 9)).readByteArray()
        val bytes = exchange(client, source, payload)
        val response = Buffer().write(bytes)
        assertEquals(bytes.size - 4, response.readIntLe())
        assertEquals(0L, response.readLongLe())
        assertEquals(1L, response.readLongLe() and 1L)
        val bodySize = response.readIntLe()
        assertTrue(bodySize >= 44 && bodySize <= response.size)
        assertEquals(0x05162463, response.readIntLe())
        assertArrayEquals(nonce, response.readByteArray(16))
        return bytes.size
    }
}

