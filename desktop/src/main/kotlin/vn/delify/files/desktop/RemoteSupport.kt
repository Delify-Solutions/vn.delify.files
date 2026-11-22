package vn.delify.files.desktop

import vn.delify.files.crypto.EncFile
import vn.delify.files.data.Connection
import vn.delify.files.data.ProviderType
import vn.delify.files.data.remote.RemoteClient
import vn.delify.files.data.remote.S3Client
import vn.delify.files.data.remote.WebDavClient
import vn.delify.files.util.joinPrefix
import vn.delify.files.util.nameFromKey
import vn.delify.files.util.safeName
import java.awt.Desktop
import java.io.File
import java.io.IOException
import java.util.Locale

/** Builds remote clients. Telegram is intentionally unsupported on desktop (TDLib is Android-only). */
object RemoteSupport {
    fun isSupported(type: ProviderType): Boolean = type != ProviderType.TELEGRAM

    fun client(connection: Connection): RemoteClient = when (connection.type) {
        ProviderType.S3 -> S3Client(connection)
        ProviderType.WEBDAV -> WebDavClient(connection)
        ProviderType.TELEGRAM -> throw UnsupportedOperationException("Telegram chưa hỗ trợ trên desktop")
    }

    fun uniqueFile(dir: File, name: String): File {
        val safe = safeName(name).ifBlank { "tep" }
        val direct = File(dir, safe)
        if (!direct.exists()) return direct
        val dot = safe.lastIndexOf('.')
        val base = if (dot > 0) safe.substring(0, dot) else safe
        val ext = if (dot > 0) safe.substring(dot) else ""
        var index = 1
        while (true) {
            val candidate = File(dir, "$base ($index)$ext")
            if (!candidate.exists()) return candidate
            index++
        }
    }

    fun uniqueDir(dir: File, name: String): File {
        val safe = safeName(name).ifBlank { "thu_muc" }
        var candidate = File(dir, safe)
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$safe ($index)")
            index++
        }
        return candidate
    }

    /** Creates a temp file that the JVM removes on exit. */
    fun createTemp(name: String): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "delify-files")
        if (!dir.isDirectory) dir.mkdirs()
        val suffix = name.substringAfterLast('.', "").let { if (it.isBlank()) ".tmp" else ".$it" }
        val prefix = safeName(name.substringBeforeLast('.', "delify")).take(24).ifBlank { "delify" }
        val file = File.createTempFile("${prefix}_", suffix, dir)
        file.deleteOnExit()
        return file
    }

    /**
     * Streams [key] to [dest]. Uses 1 MiB range reads so large downloads never load into memory.
     */
    fun downloadToFile(
        client: RemoteClient,
        key: String,
        expectedSize: Long,
        dest: File,
        onProgress: (Long, Long) -> Unit,
    ) {
        val known = when {
            expectedSize > 0L -> expectedSize
            else -> runCatching { client.head(key) }.getOrDefault(-1L)
        }
        dest.parentFile?.mkdirs()
        var offset = 0L
        dest.outputStream().use { out ->
            if (known == 0L) return@use
            if (known > 0L) {
                while (offset < known) {
                    val end = (offset + CHUNK_SIZE - 1).coerceAtMost(known - 1)
                    val block = client.getRange(key, offset, end)
                    if (block.isEmpty()) break
                    out.write(block)
                    offset += block.size
                    onProgress(offset, known)
                }
            } else {
                // Unknown length: read until the server stops returning data.
                while (true) {
                    val end = offset + CHUNK_SIZE - 1
                    val block = client.getRange(key, offset, end)
                    if (block.isEmpty()) break
                    out.write(block)
                    offset += block.size
                    onProgress(offset, -1L)
                    if (block.size < CHUNK_SIZE) break
                }
            }
        }
        if (known > 0L && dest.length() != known) {
            // Non-fatal: some servers truncate range responses, but never leave a corrupt file silently.
            dest.delete()
            throw IOException("Tải xuống không đầy đủ (${dest.length()}/$known bytes)")
        }
    }

    fun readBytes(
        client: RemoteClient,
        key: String,
        expectedSize: Long,
        maxBytes: Long,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): ByteArray {
        val known = when {
            expectedSize > 0L -> expectedSize
            else -> runCatching { client.head(key) }.getOrDefault(-1L)
        }
        if (known > maxBytes) throw IOException("Tệp quá lớn để xem trước (${known} bytes)")
        val out = java.io.ByteArrayOutputStream(if (known > 0) known.toInt() else 64 * 1024)
        var offset = 0L
        while (true) {
            val end = offset + CHUNK_SIZE - 1
            val block = client.getRange(key, offset, end)
            if (block.isEmpty()) break
            out.write(block)
            offset += block.size
            onProgress(offset, known)
            if (offset > maxBytes) throw IOException("Tệp quá lớn để xem trước (${offset} bytes)")
            if (known > 0 && offset >= known) break
            if (block.size < CHUNK_SIZE) break
        }
        return out.toByteArray()
    }

    /**
     * Downloads a remote entry to [dest], decrypting `.enc` objects when [passphrase] is provided.
     * Returns the plaintext file.
     */
    fun materialize(
        client: RemoteClient,
        key: String,
        size: Long,
        dest: File,
        passphrase: String?,
        onProgress: (Long, Long) -> Unit,
    ): File {
        if (EncFile.isEncrypted(key)) {
            require(!passphrase.isNullOrBlank()) { "Cần mã khoá để giải mã tệp" }
            EncFile.decryptToFile(client, key, passphrase, dest) { done ->
                onProgress(done, -1L)
            }
        } else {
            downloadToFile(client, key, size, dest, onProgress)
        }
        return dest
    }

    /**
     * Uploads [local] into [prefix], encrypting first when the connection asks for it.
     * [passphrase] is only required for encrypted connections.
     */
    fun upload(
        client: RemoteClient,
        connection: Connection,
        local: File,
        prefix: String,
        passphrase: String?,
        onProgress: (Long, Long) -> Unit,
    ): String {
        var key = joinPrefix(prefix, safeName(local.name))
        if (connection.encryptUploads) {
            if (passphrase.isNullOrBlank()) throw IOException("Cần mã khoá để mã hoá tệp tải lên")
            val temp = createTemp("enc_${local.name}")
            try {
                val encrypted = EncFile.encryptFile(local, passphrase, temp) { done ->
                    onProgress(done, local.length())
                }
                key = EncFile.encryptedKey(key)
                client.put(encrypted.file, key, encrypted.sha256Hex) { done ->
                    onProgress(done, encrypted.encryptedSize)
                }
            } finally {
                temp.delete()
            }
        } else {
            client.put(local, key, null) { done ->
                onProgress(done, local.length())
            }
        }
        return key
    }

    /** Recursively deletes a remote folder (all objects under [prefix]). Returns deleted count. */
    fun deleteTree(client: RemoteClient, prefix: String, onProgress: (String) -> Unit = {}): Int {
        var count = 0
        val queue = ArrayDeque<String>()
        queue.add(prefix)
        val files = ArrayList<String>()
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val listing = client.list(current)
            for (entry in listing.entries) {
                if (entry.isDir) {
                    queue.add(entry.key)
                } else {
                    files.add(entry.key)
                }
            }
        }
        for (key in files) {
            client.delete(key)
            count++
            onProgress(key)
        }
        runCatching { client.delete(prefix) }
        return count
    }

    fun openWithOs(file: File) {
        if (!Desktop.isDesktopSupported()) {
            throw IOException("Hệ thống không hỗ trợ mở tệp bằng ứng dụng mặc định")
        }
        val desktop = Desktop.getDesktop()
        if (!desktop.isSupported(Desktop.Action.OPEN)) {
            throw IOException("Hệ thống không hỗ trợ mở tệp bằng ứng dụng mặc định")
        }
        desktop.open(file)
    }

    fun downloadFileName(key: String): String {
        val plain = EncFile.displayName(key).ifBlank { nameFromKey(key) }
        return safeName(plain).ifBlank { "tep" }
    }

    fun typeLabel(type: ProviderType): String = when (type) {
        ProviderType.S3 -> "S3"
        ProviderType.WEBDAV -> "WebDAV"
        ProviderType.TELEGRAM -> "Telegram"
    }

    fun sizeOrDash(size: Long): String = if (size > 0) vn.delify.files.util.formatBytes(size) else "—"

    fun lower(s: String): String = s.lowercase(Locale.US)

    private const val CHUNK_SIZE = 1024L * 1024L
}
