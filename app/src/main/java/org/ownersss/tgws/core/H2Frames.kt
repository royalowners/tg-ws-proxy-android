package org.ownersss.tgws.core

import okio.Buffer
import java.security.SecureRandom

/** HTTP /api takes a single MTProto message, without the client's transport header or padding. */
internal object H2Frames {
    const val MAX_PACKET = 4 * 1024 * 1024
    private const val ABRIDGED = 0xef
    private const val PADDED = 0xdd
    private val random = SecureRandom()

    fun read(tag: Int, plain: (Int) -> ByteArray): ByteArray {
        val n = if (tag == ABRIDGED) {
            val words = plain(1)[0].toInt() and 127 // bit 7 asks for quick ack
            4 * if (words < 127) words else Buffer().write(plain(3)).writeByte(0).readIntLe()
        } else {
            Buffer().write(plain(4)).readIntLe() and Int.MAX_VALUE
        }
        require(n in 24..(MAX_PACKET + if (tag == PADDED) 256 else 0))
        val data = plain(n)
        val length = when {
            tag != PADDED -> n
            unencrypted(data) -> {
                val payload = Buffer().write(data, 16, 4).readIntLe()
                require(payload in 4..n - 20 && n - 20 - payload <= 256)
                20 + payload
            }
            else -> n - (n - 24) % 16
        }
        require(length <= MAX_PACKET && length % 4 == 0)
        return if (length == n) data else data.copyOf(length)
    }

    fun unencrypted(data: ByteArray) = (0..7).all { data[it].toInt() == 0 }

    fun encode(tag: Int, data: ByteArray): ByteArray {
        require(data.isNotEmpty() && data.size <= MAX_PACKET && data.size % 4 == 0)
        val buf = Buffer()
        if (tag == ABRIDGED) {
            val words = data.size / 4
            if (words < 127) buf.writeByte(words) else buf.writeIntLe((words shl 8) or 127)
            return buf.write(data).readByteArray()
        }
        val pad = if (tag == PADDED) ByteArray(random.nextInt(4)).also(random::nextBytes) else byteArrayOf()
        return buf.writeIntLe(data.size + pad.size).write(data).write(pad).readByteArray()
    }
}
