package vn.delify.files.ui.preview

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import vn.delify.files.crypto.EncFile
import vn.delify.files.crypto.EncHeader
import vn.delify.files.data.remote.RemoteClient
import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.SecretKey

/**
 * Streams a remote object (optionally an [EncFile] container) through Media3,
 * exposing only plaintext bytes and supporting random seeks.
 */
class RemoteMediaDataSource(
    private val client: RemoteClient,
    private val key: String,
    private val passphrase: String?,
) : BaseDataSource(true) {

    private val encrypted = EncFile.isEncrypted(key)
    private var header: EncHeader? = null
    private var secret: SecretKey? = null
    private var totalSize = 0L
    private var plainPosition = 0L
    private var endPosition = 0L
    private var started = false

    private var cachedBlockIndex = -1L
    private var cachedBlock = ByteArray(0)
    private var cachedChunkIndex = -1
    private var cachedChunk = ByteArray(0)

    override fun open(dataSpec: DataSpec): Long {
        if (started) close()
        if (encrypted) {
            val (h, _) = EncFile.readHeader(client, key)
            val pass = passphrase ?: throw IOException("Cần mã khoá để phát tệp")
            header = h
            secret = EncFile.deriveKey(pass, h.salt)
            totalSize = h.plainSize
        } else {
            totalSize = client.head(key).coerceAtLeast(0)
        }
        cachedBlockIndex = -1L
        cachedBlock = ByteArray(0)
        cachedChunkIndex = -1
        cachedChunk = ByteArray(0)

        plainPosition = dataSpec.position.coerceAtLeast(0)
        val requestedEnd = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            totalSize
        } else {
            plainPosition + dataSpec.length
        }
        endPosition = requestedEnd.coerceAtMost(totalSize).coerceAtLeast(plainPosition)
        transferStarted(dataSpec)
        started = true
        return endPosition - plainPosition
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (plainPosition >= endPosition) return C.RESULT_END_OF_INPUT

        var written = 0
        while (written < length && plainPosition < endPosition) {
            val block = currentBlock() ?: break
            val blockOffset = (plainPosition - blockStart()).toInt()
            if (blockOffset >= block.size) break
            val remaining = (endPosition - plainPosition)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
            val count = minOf(
                length - written,
                block.size - blockOffset,
                remaining,
            )
            System.arraycopy(block, blockOffset, buffer, offset + written, count)
            written += count
            plainPosition += count
        }

        if (written == 0) return C.RESULT_END_OF_INPUT
        bytesTransferred(written)
        return written
    }

    override fun getUri(): Uri = Uri.parse("zipfiles://remote")

    override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

    override fun close() {
        if (started) {
            started = false
            transferEnded()
        }
        header = null
        secret = null
        cachedBlockIndex = -1L
        cachedBlock = ByteArray(0)
        cachedChunkIndex = -1
        cachedChunk = ByteArray(0)
    }

    private fun blockStart(): Long {
        return if (encrypted) {
            val h = header ?: return 0L
            (plainPosition / h.chunkSize) * h.chunkSize
        } else {
            (plainPosition / BLOCK_SIZE) * BLOCK_SIZE
        }
    }

    /** Returns the decoded block containing [plainPosition], or null at EOF. */
    private fun currentBlock(): ByteArray? {
        return if (encrypted) currentChunk() else currentPlainBlock()
    }

    private fun currentPlainBlock(): ByteArray? {
        if (plainPosition >= totalSize) return null
        val index = plainPosition / BLOCK_SIZE
        if (index == cachedBlockIndex) return cachedBlock
        val start = index * BLOCK_SIZE
        val end = minOf(start + BLOCK_SIZE, totalSize) - 1
        val bytes = if (end >= start) client.getRange(key, start, end) else ByteArray(0)
        cachedBlockIndex = index
        cachedBlock = bytes
        return bytes
    }

    private fun currentChunk(): ByteArray? {
        val h = header ?: return null
        val secretKey = secret ?: throw IOException("Sai mã khoá")
        if (plainPosition >= totalSize) return null
        val index = (plainPosition / h.chunkSize).toInt()
        if (index == cachedChunkIndex) return cachedChunk
        val cipherBytes = EncFile.readCipherChunk(client, key, h, index)
        val plain = try {
            EncFile.decryptChunk(cipherBytes, index, secretKey, h)
        } catch (e: GeneralSecurityException) {
            throw IOException("Sai mã khoá", e)
        }
        cachedChunkIndex = index
        cachedChunk = plain
        return plain
    }

    companion object {
        private const val BLOCK_SIZE = 1L shl 20
    }
}

class RemoteMediaDataSourceFactory(
    private val client: RemoteClient,
    private val key: String,
    private val passphrase: String?,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = RemoteMediaDataSource(client, key, passphrase)
}
