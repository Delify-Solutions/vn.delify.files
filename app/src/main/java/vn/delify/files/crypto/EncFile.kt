package vn.delify.files.crypto

import vn.delify.files.data.remote.RemoteClient
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class EncHeader(
    val salt: ByteArray,
    val noncePrefix: ByteArray,
    val chunkSize: Int,
    val encryptedSize: Long,
) {
    val plainSize: Long
        get() {
            val payload = encryptedSize - EncFile.HEADER_SIZE
            if (payload <= 0) return 0
            return (payload - 16L * chunkCount()).coerceAtLeast(0)
        }

    fun chunkCount(): Int {
        val payload = encryptedSize - EncFile.HEADER_SIZE
        if (payload <= 0) return 1
        val perChunk = chunkSize.toLong() + 16L
        val count = (payload + perChunk - 1) / perChunk
        return count.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }

    fun chunkCipherStart(index: Int): Long =
        EncFile.HEADER_SIZE + index.toLong() * (chunkSize.toLong() + 16L)

    fun chunkCipherLength(index: Int): Long {
        val start = chunkCipherStart(index)
        return if (index == chunkCount() - 1) {
            (encryptedSize - start).coerceAtLeast(0)
        } else {
            chunkSize.toLong() + 16L
        }
    }
}

data class EncryptResult(val file: File, val sha256Hex: String, val encryptedSize: Long)

object EncFile {
    const val HEADER_SIZE = 40
    const val CHUNK_SIZE = 1 shl 20
    const val SUFFIX = ".enc"

    private const val MAGIC = "ZFENC001"
    private const val VERSION = 1
    private const val SALT_SIZE = 16
    private const val NONCE_PREFIX_SIZE = 8
    private const val PBKDF2_ITERATIONS = 150_000
    private const val KEY_BITS = 256

    private val keyCache = ConcurrentHashMap<String, SecretKey>()

    fun isEncrypted(key: String): Boolean = key.endsWith(SUFFIX, ignoreCase = true)

    fun encryptedKey(key: String): String = if (isEncrypted(key)) key else key + SUFFIX

    fun displayName(key: String): String {
        var name = key.substringAfterLast('/')
        if (isEncrypted(name)) name = name.dropLast(SUFFIX.length)
        return name.ifBlank { key }
    }

    fun parseHeader(bytes: ByteArray, encryptedSize: Long): EncHeader {
        if (bytes.size < HEADER_SIZE) throw IOException("Tệp mã hoá không hợp lệ")
        val magic = bytes.copyOfRange(0, 8).toString(Charsets.US_ASCII)
        if (magic != MAGIC) throw IOException("Tệp mã hoá không hợp lệ")
        if ((bytes[8].toInt() and 0xFF) != VERSION) throw IOException("Phiên bản mã hoá không hỗ trợ")
        if (encryptedSize < HEADER_SIZE) throw IOException("Tệp mã hoá không hợp lệ")
        val salt = bytes.copyOfRange(9, 9 + SALT_SIZE)
        val noncePrefix = bytes.copyOfRange(9 + SALT_SIZE, 9 + SALT_SIZE + NONCE_PREFIX_SIZE)
        val buf = ByteBuffer.wrap(bytes, 9 + SALT_SIZE + NONCE_PREFIX_SIZE, 4).order(ByteOrder.BIG_ENDIAN)
        val chunkSize = buf.int
        if (chunkSize <= 0) throw IOException("Tệp mã hoá không hợp lệ")
        return EncHeader(salt, noncePrefix, chunkSize, encryptedSize)
    }

    fun readHeader(client: RemoteClient, key: String): Pair<EncHeader, Long> {
        val size = client.head(key)
        if (size < HEADER_SIZE) throw IOException("Tệp mã hoá không hợp lệ")
        val bytes = client.getRange(key, 0, HEADER_SIZE - 1L)
        return parseHeader(bytes, size) to size
    }

    fun deriveKey(passphrase: String, salt: ByteArray): SecretKey {
        val cacheKey = passphrase + ":" + Base64.getEncoder().encodeToString(salt)
        keyCache[cacheKey]?.let { return it }
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val raw = factory.generateSecret(spec).encoded
        spec.clearPassword()
        val secret = SecretKeySpec(raw, "AES")
        keyCache[cacheKey] = secret
        return secret
    }

    fun decryptChunk(
        cipherBytes: ByteArray,
        index: Int,
        key: SecretKey,
        header: EncHeader,
    ): ByteArray {
        val nonce = ByteBuffer.allocate(NONCE_PREFIX_SIZE + 4)
            .order(ByteOrder.BIG_ENDIAN)
            .put(header.noncePrefix)
            .putInt(index)
            .array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        return cipher.doFinal(cipherBytes)
    }

    fun readCipherChunk(client: RemoteClient, key: String, header: EncHeader, index: Int): ByteArray {
        val start = header.chunkCipherStart(index)
        val length = header.chunkCipherLength(index)
        if (length <= 0) return ByteArray(0)
        return client.getRange(key, start, start + length - 1)
    }

    fun checkPassphrase(client: RemoteClient, key: String, passphrase: String): Boolean {
        return try {
            val (header, _) = readHeader(client, key)
            val secret = deriveKey(passphrase, header.salt)
            val chunk = readCipherChunk(client, key, header, 0)
            decryptChunk(chunk, 0, secret, header)
            true
        } catch (e: AEADBadTagException) {
            false
        } catch (e: GeneralSecurityException) {
            false
        } catch (e: IOException) {
            throw e
        }
    }

    fun encryptFile(
        src: File,
        passphrase: String,
        tempFile: File,
        onProgress: (Long) -> Unit,
    ): EncryptResult {
        val random = SecureRandom()
        val salt = ByteArray(SALT_SIZE).also { random.nextBytes(it) }
        val noncePrefix = ByteArray(NONCE_PREFIX_SIZE).also { random.nextBytes(it) }
        val secret = deriveKey(passphrase, salt)
        val digest = MessageDigest.getInstance("SHA-256")
        val header = buildHeader(salt, noncePrefix, CHUNK_SIZE)

        tempFile.parentFile?.mkdirs()
        var written = 0L
        var plainDone = 0L
        val plainBuffer = ByteArray(CHUNK_SIZE)

        BufferedInputStream(FileInputStream(src)).use { input ->
            BufferedOutputStream(FileOutputStream(tempFile)).use { output ->
                output.write(header)
                digest.update(header)
                written += header.size

                var index = 0
                var eof = false
                while (!eof) {
                    var read = 0
                    while (read < CHUNK_SIZE) {
                        val n = input.read(plainBuffer, read, CHUNK_SIZE - read)
                        if (n < 0) {
                            eof = true
                            break
                        }
                        read += n
                    }
                    if (read == 0 && index > 0) break
                    val chunk = encryptChunk(plainBuffer.copyOf(read), index, secret, noncePrefix)
                    output.write(chunk)
                    digest.update(chunk)
                    written += chunk.size
                    plainDone += read
                    onProgress(plainDone)
                    index++
                    if (eof) break
                }
            }
        }

        val hex = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return EncryptResult(tempFile, hex, written)
    }

    fun decryptToFile(
        client: RemoteClient,
        key: String,
        passphrase: String,
        dest: File,
        onProgress: (Long) -> Unit,
    ) {
        val (header, _) = readHeader(client, key)
        val secret = deriveKey(passphrase, header.salt)
        dest.parentFile?.mkdirs()
        var done = 0L
        BufferedOutputStream(FileOutputStream(dest)).use { output ->
            for (index in 0 until header.chunkCount()) {
                val chunk = decryptChunkSafely(client, key, header, index, secret)
                output.write(chunk)
                done += chunk.size
                onProgress(done)
            }
        }
    }

    fun decryptToBytes(
        client: RemoteClient,
        key: String,
        passphrase: String,
        maxBytes: Long = 96L * 1024 * 1024,
    ): ByteArray {
        val (header, _) = readHeader(client, key)
        if (header.plainSize > maxBytes) {
            throw IOException("Tệp quá lớn để xem trước (${header.plainSize} bytes)")
        }
        val secret = deriveKey(passphrase, header.salt)
        val out = java.io.ByteArrayOutputStream(header.plainSize.coerceAtMost(maxBytes).toInt())
        for (index in 0 until header.chunkCount()) {
            out.write(decryptChunkSafely(client, key, header, index, secret))
        }
        return out.toByteArray()
    }

    fun plainSizeOf(client: RemoteClient, key: String): Long = readHeader(client, key).first.plainSize

    private fun decryptChunkSafely(
        client: RemoteClient,
        key: String,
        header: EncHeader,
        index: Int,
        secret: SecretKey,
    ): ByteArray {
        val cipherBytes = readCipherChunk(client, key, header, index)
        return try {
            decryptChunk(cipherBytes, index, secret, header)
        } catch (e: AEADBadTagException) {
            throw IOException("Sai mã khoá", e)
        } catch (e: GeneralSecurityException) {
            throw IOException("Sai mã khoá", e)
        }
    }

    private fun encryptChunk(
        plain: ByteArray,
        index: Int,
        key: SecretKey,
        noncePrefix: ByteArray,
    ): ByteArray {
        val nonce = ByteBuffer.allocate(NONCE_PREFIX_SIZE + 4)
            .order(ByteOrder.BIG_ENDIAN)
            .put(noncePrefix)
            .putInt(index)
            .array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        return cipher.doFinal(plain)
    }

    private fun buildHeader(salt: ByteArray, noncePrefix: ByteArray, chunkSize: Int): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        buf.put(MAGIC.toByteArray(Charsets.US_ASCII))
        buf.put(VERSION.toByte())
        buf.put(salt)
        buf.put(noncePrefix)
        buf.putInt(chunkSize)
        buf.put(ByteArray(3))
        return buf.array()
    }
}
