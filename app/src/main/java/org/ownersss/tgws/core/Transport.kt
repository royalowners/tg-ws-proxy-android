package org.ownersss.tgws.core

import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.ByteString
import okio.ByteString.Companion.toByteString
import okio.ByteString.Companion.decodeHex
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

private val random = SecureRandom()
private fun noise(size: Int) = ByteArray(size).also(random::nextBytes)

internal fun mac(key: ByteArray, bytes: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(bytes)

internal class SecretMismatch : IllegalArgumentException()
internal class ExpiredHello : IllegalArgumentException()
internal class ReplayedHello : IllegalArgumentException()

internal class ReplayCache(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val seen = LinkedHashMap<ByteString, Long>()

    @Synchronized fun firstSeen(nonce: ByteString): Boolean {
        val now = clock()
        val iterator = seen.entries.iterator()
        while (iterator.hasNext() && now - iterator.next().value >= 241_000) iterator.remove()
        if (nonce in seen || seen.size >= 65536) return false
        seen[nonce] = now
        return true
    }
}

internal val replayCache = ReplayCache()

internal fun readProxyHeader(source: BufferedSource) {
    val end = source.indexOf(10, 0, 107)
    require(end >= 1 && source.buffer[end - 1].toInt() == 13)
    val parts = source.readUtf8LineStrict(107).split(' ')
    require(parts.first() == "PROXY")
    if (parts.getOrNull(1) == "UNKNOWN") return
    require(parts.size == 6 && parts[1] in listOf("TCP4", "TCP6"))
    require(parts.takeLast(2).all { it.toIntOrNull() in 0..65535 })
    // The listener is loopback-only. Never use a supplied address for routing.
}

private fun Buffer.u16() = readShort().toInt() and 65535

private fun clientOptions(hello: ByteArray): Pair<Int, Boolean> {
    val suites = mutableSetOf<Int>()
    var hybrid = false
    // Some Telegram clients send only a partial ClientHello.
    try {
        val input = Buffer().write(hello, 43, hello.size - 43)
        input.skip(input.readByte().toLong() and 255)
        val ciphers = Buffer().write(input.readByteArray(input.u16().toLong()))
        while (ciphers.size >= 2) suites += ciphers.u16()
        input.skip(input.readByte().toLong() and 255)
        val extensions = Buffer().write(input.readByteArray(input.u16().toLong()))
        while (extensions.size >= 4) {
            val type = extensions.u16()
            val data = Buffer().write(extensions.readByteArray(extensions.u16().toLong()))
            if (type != 51 || data.u16().toLong() != data.size) continue
            while (data.size >= 4) {
                val group = data.u16()
                val length = data.u16()
                data.skip(length.toLong())
                if (group == 0x11ec && length == 1216) hybrid = true
            }
        }
    } catch (_: java.io.EOFException) { /* use supported fields only */ }
    return (listOf(0x1301, 0x1303, 0x1302).firstOrNull { it in suites } ?: 0x1301) to hybrid
}

// Telegram's ee transport wraps local packets in TLS-shaped records.
// The outer connection to Telegram uses real TLS with certificate verification.
internal fun reply(hello: ByteArray, key: ByteArray, now: Long): ByteArray {
    require(hello.size >= 43 && hello[0].toInt() == 22 && hello[5].toInt() == 1)
    val nonce = hello.copyOfRange(11, 43)
    val check = mac(key, hello.copyOf().apply { fill(0, 11, 43) })
    if (!MessageDigest.isEqual(nonce.copyOf(28), check.copyOf(28))) throw SecretMismatch()
    val stamp = Buffer().write(nonce, 28, 4).readIntLe() xor Buffer().write(check, 28, 4).readIntLe()
    if (abs((stamp.toLong() and 0xffffffffL) - now) > 120) throw ExpiredHello()
    // Flowseal uses a zeroed session ID when the client does not supply one.
    val sessionId = if (hello.size >= 76 && hello[43].toInt() == 32)
        hello.copyOfRange(44, 76) else ByteArray(32)
    val (suite, hybrid) = clientOptions(hello)
    val share = noise(if (hybrid) 1120 else 32)
    share[share.lastIndex] = (share.last().toInt() and 127).toByte()
    val extensions = Buffer().write("002b00020304".decodeHex())
        .writeShort(51).writeShort(4 + share.size).writeShort(if (hybrid) 0x11ec else 29)
        .writeShort(share.size).write(share).readByteArray()
    val body = Buffer().writeShort(0x0303).write(ByteArray(32))
        .writeByte(32).write(sessionId).writeShort(suite).writeByte(0)
        .writeShort(extensions.size).write(extensions).readByteArray()
    val padding = noise(64 + random.nextInt(97))
    val answer = Buffer()
        .writeByte(22).writeShort(0x0303).writeShort(body.size + 4)
        .writeInt(0x02000000 or body.size).write(body)
        .write("140303000101170303".decodeHex())
        .writeShort(padding.size).write(padding).readByteArray()
    mac(key, nonce + answer).copyInto(answer, 11)
    return answer
}

internal class LocalStream(
    private val source: BufferedSource,
    private val sink: BufferedSink,
    key: ByteArray,
    cache: ReplayCache? = null
) {
    private val framed = source.request(1) && source.buffer[0].toInt() == 22
    private val data = Buffer()
    init {
        if (framed) {
            val head = source.readByteArray(5)
            val count = Buffer().write(head, 3, 2).readShort().toInt() and 65535
            require(count in 38..16384)
            val hello = head + source.readByteArray(count.toLong())
            val response = reply(hello, key, System.currentTimeMillis() / 1000)
            if (cache?.firstSeen(hello.toByteString(11, 32)) == false) throw ReplayedHello()
            sink.write(response).flush()
        }
    }

    fun read(count: Int): ByteArray {
        if (!framed) return source.readByteArray(count.toLong())
        while (data.size < count) {
            val type = source.readByte().toInt()
            require(source.readShort().toInt() == 0x0303)
            val length = source.readShort().toInt()
            when (type) {
                20 -> require(length == 1 && source.readByte().toInt() == 1)
                23 -> {
                    require(length in 1..16384)
                    source.readFully(data, length.toLong())
                }
                else -> error("Invalid record")
            }
        }
        return data.readByteArray(count.toLong())
    }

    fun write(bytes: ByteArray) {
        if (!framed) sink.write(bytes)
        else {
            var offset = 0
            while (offset < bytes.size) {
                val n = minOf(16384, bytes.size - offset)
                sink.writeByte(23).writeShort(0x0303).writeShort(n).write(bytes, offset, n)
                offset += n
            }
        }
        sink.flush()
    }
}

// Obfuscated2 uses independent CTR streams in each direction. Only the
// initiating side consumes 64 bytes of keystream during negotiation.
internal fun ctr(init: ByteArray, key: ByteArray?, reverse: Boolean = false): Cipher {
    val material = init.copyOfRange(8, 56)
    if (reverse) material.reverse()
    val seed = material.copyOf(32)
    val aes = if (key == null) seed else MessageDigest.getInstance("SHA-256").digest(seed + key)
    return Cipher.getInstance("AES/CTR/NoPadding").apply {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(aes, "AES"), IvParameterSpec(material, 32, 16))
    }
}

private val reserved = setOf("HEAD", "POST", "GET ", "eeeeeeee", "dddddddd", "16030102")
    .map { if (it.length == 4) Buffer().writeUtf8(it).readInt() else it.toLong(16).toInt() }

internal fun randomInit(): ByteArray {
    while (true) {
        val bytes = noise(64)
        val first = Buffer().write(bytes)
        if ((bytes[0].toInt() and 255) !in listOf(0xef, 22) &&
            first.readInt() !in reserved && first.readInt() != 0) return bytes
    }
}

internal class Transport(client: ByteArray, key: ByteArray) {
    internal val readClient = ctr(client, key)
    internal val writeClient = ctr(client, key, true)
    private val plain = readClient.update(client)
    internal val tag = plain[56].toInt() and 255
    private val requested = Buffer().write(plain, 60, 2).readShortLe().toInt()
    val test = abs(requested) >= 10000
    val dc = if (!test) requested else requested % 10000
    val relay = randomInit()
    private val writeRelay = ctr(relay, null)
    private val readRelay = ctr(relay, null, true)

    init {
        require(tag == 0xdd || tag == 0xee || tag == 0xef)
        require((57..59).all { plain[it] == plain[56] })
        if (test) require(abs(requested) in 10001..10003)
        else require(abs(dc) in 1..5 || abs(dc) == 203)
        plain.copyInto(relay, 56, 56, 60)
        relay[60] = dc.toByte()
        relay[61] = (dc shr 8).toByte()
        writeRelay.update(relay).copyInto(relay, 56, 56)
    }

    fun downstream(bytes: ByteArray): ByteArray = writeClient.update(readRelay.update(bytes))

    // Emit exactly one MTProto packet per WebSocket message, even when the
    // input consists of fragmented records or several packets back to back.
    fun upstream(stream: LocalStream): ByteArray {
        val head = Buffer()
        val size = if (tag == 0xef) {
            val first = readClient.update(stream.read(1))
            head.write(first)
            val words = first[0].toInt() and 127
            if (words < 127) words * 4 else {
                val extended = readClient.update(stream.read(3))
                head.write(extended)
                Buffer().write(extended).writeByte(0).readIntLe() * 4
            }
        } else {
            val length = readClient.update(stream.read(4))
            head.write(length)
            Buffer().write(length).readIntLe() and Int.MAX_VALUE
        }
        require(size in 1..(4 * 1024 * 1024))
        return writeRelay.update(head.write(readClient.update(stream.read(size))).readByteArray())
    }
}
