package vn.delify.files

import vn.delify.files.crypto.EncFile
import vn.delify.files.crypto.EncHeader
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.GeneralSecurityException
import java.security.SecureRandom

class EncFileTest {

    @Test
    fun encryptDecryptRoundTripMultipleChunks() {
        val random = SecureRandom()
        val plain = ByteArray(EncFile.CHUNK_SIZE * 2 + 12345).also { random.nextBytes(it) }
        val src = File.createTempFile("enc-src", ".bin").apply { writeBytes(plain) }
        val enc = File.createTempFile("enc-out", EncFile.SUFFIX)
        val passphrase = "mật-khẩu-123"
        try {
            var lastProgress = 0L
            val result = EncFile.encryptFile(src, passphrase, enc) { lastProgress = it }
            val bytes = enc.readBytes()
            val header = EncFile.parseHeader(bytes.copyOfRange(0, EncFile.HEADER_SIZE), bytes.size.toLong())

            assertEquals(EncFile.HEADER_SIZE.toLong() + plain.size + 16L * 3, result.encryptedSize)
            assertEquals(3, header.chunkCount())
            assertEquals(plain.size.toLong(), header.plainSize)
            assertEquals(plain.size.toLong(), lastProgress)
            assertEquals(result.encryptedSize, enc.length())
            assertFalse(result.sha256Hex.isBlank())
            assertEquals(64, result.sha256Hex.length)

            val key = EncFile.deriveKey(passphrase, header.salt)
            val decrypted = decryptAll(bytes, header, key)
            assertArrayEquals(plain, decrypted)
        } finally {
            src.delete()
            enc.delete()
        }
    }

    @Test
    fun emptyFileUsesSingleEmptyChunk() {
        val src = File.createTempFile("enc-empty", ".bin")
        val enc = File.createTempFile("enc-empty-out", EncFile.SUFFIX)
        try {
            val result = EncFile.encryptFile(src, "pw", enc) {}
            val bytes = enc.readBytes()
            val header = EncFile.parseHeader(bytes.copyOfRange(0, EncFile.HEADER_SIZE), bytes.size.toLong())
            assertEquals(1, header.chunkCount())
            assertEquals(0L, header.plainSize)
            assertEquals(EncFile.HEADER_SIZE + 16L, result.encryptedSize)
            val key = EncFile.deriveKey("pw", header.salt)
            assertEquals(0, decryptAll(bytes, header, key).size)
        } finally {
            src.delete()
            enc.delete()
        }
    }

    @Test
    fun exactChunkMultipleHasNoTrailingEmptyChunk() {
        val plain = ByteArray(EncFile.CHUNK_SIZE) { (it * 31).toByte() }
        val src = File.createTempFile("enc-exact", ".bin").apply { writeBytes(plain) }
        val enc = File.createTempFile("enc-exact-out", EncFile.SUFFIX)
        try {
            val result = EncFile.encryptFile(src, "pw", enc) {}
            val bytes = enc.readBytes()
            val header = EncFile.parseHeader(bytes.copyOfRange(0, EncFile.HEADER_SIZE), bytes.size.toLong())
            assertEquals(1, header.chunkCount())
            assertEquals(plain.size.toLong(), header.plainSize)
            assertEquals(EncFile.HEADER_SIZE + plain.size + 16L, result.encryptedSize)
            val key = EncFile.deriveKey("pw", header.salt)
            assertArrayEquals(plain, decryptAll(bytes, header, key))
        } finally {
            src.delete()
            enc.delete()
        }
    }

    @Test
    fun wrongPassphraseFailsAuthentication() {
        val src = File.createTempFile("enc-wrong", ".bin").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        val enc = File.createTempFile("enc-wrong-out", EncFile.SUFFIX)
        try {
            EncFile.encryptFile(src, "right", enc) {}
            val bytes = enc.readBytes()
            val header = EncFile.parseHeader(bytes.copyOfRange(0, EncFile.HEADER_SIZE), bytes.size.toLong())
            val wrongKey = EncFile.deriveKey("wrong", header.salt)
            val cipherChunk = bytes.copyOfRange(
                header.chunkCipherStart(0).toInt(),
                (header.chunkCipherStart(0) + header.chunkCipherLength(0)).toInt(),
            )
            assertThrows(GeneralSecurityException::class.java) {
                EncFile.decryptChunk(cipherChunk, 0, wrongKey, header)
            }
        } finally {
            src.delete()
            enc.delete()
        }
    }

    @Test
    fun headerGeometryIsConsistent() {
        val random = SecureRandom()
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val noncePrefix = ByteArray(8).also { random.nextBytes(it) }
        val header = EncHeader(
            salt = salt,
            noncePrefix = noncePrefix,
            chunkSize = EncFile.CHUNK_SIZE,
            encryptedSize = EncFile.HEADER_SIZE + EncFile.CHUNK_SIZE + 10L + 16L * 2,
        )
        assertEquals(2, header.chunkCount())
        assertEquals(EncFile.CHUNK_SIZE + 10L, header.plainSize)
        assertEquals(EncFile.HEADER_SIZE.toLong(), header.chunkCipherStart(0))
        assertEquals(EncFile.CHUNK_SIZE + 16L, header.chunkCipherLength(0))
        assertEquals(EncFile.HEADER_SIZE + EncFile.CHUNK_SIZE + 16L, header.chunkCipherStart(1))
        assertEquals(26L, header.chunkCipherLength(1))
    }

    @Test
    fun keyHelpers() {
        assertTrue(EncFile.isEncrypted("a/b/photo.jpg.enc"))
        assertFalse(EncFile.isEncrypted("a/b/photo.jpg"))
        assertEquals("a/b/photo.jpg.enc", EncFile.encryptedKey("a/b/photo.jpg"))
        assertEquals("a/b/photo.jpg.enc", EncFile.encryptedKey("a/b/photo.jpg.enc"))
        assertEquals("photo.jpg", EncFile.displayName("a/b/photo.jpg.enc"))
        assertEquals("photo.jpg", EncFile.displayName("a/b/photo.jpg"))
    }

    private fun decryptAll(bytes: ByteArray, header: EncHeader, key: javax.crypto.SecretKey): ByteArray {
        val out = ByteArrayOutputStream()
        for (index in 0 until header.chunkCount()) {
            val start = header.chunkCipherStart(index).toInt()
            val end = start + header.chunkCipherLength(index).toInt()
            out.write(EncFile.decryptChunk(bytes.copyOfRange(start, end), index, key, header))
        }
        return out.toByteArray()
    }
}
