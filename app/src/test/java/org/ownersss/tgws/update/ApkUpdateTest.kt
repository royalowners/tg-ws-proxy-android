package org.ownersss.tgws.update

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ApkUpdateTest {
    @Test fun rejectsTamperingAndOversizeDownloads() {
        val file = File.createTempFile("test", ".apk")
        val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        try {
            copyVerified("abc".byteInputStream(), file, digest, 3)
            assertEquals("abc", file.readText())
            assertThrows(IllegalArgumentException::class.java) {
                copyVerified("abd".byteInputStream(), file, digest)
            }
            assertThrows(IllegalArgumentException::class.java) {
                copyVerified("abc".byteInputStream(), file, digest, 2)
            }
        } finally {
            file.delete()
        }
    }
}
