package vn.delify.files.tg

import vn.delify.files.data.Connection
import vn.delify.files.data.RemoteEntry
import vn.delify.files.data.RemoteListing
import vn.delify.files.data.remote.RemoteClient
import vn.delify.files.data.remote.RemoteException
import vn.delify.files.util.mimeTypeFor
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File

/**
 * Telegram storage backend: files are documents in "Saved Messages".
 * Keys look like tg/<messageId>/<fileId>/<size>/<name>; folders are not supported.
 */
class TelegramClient(override val connection: Connection) : RemoteClient {

    override fun list(prefix: String): RemoteListing {
        val messages = runBlocking {
            if (!TdClient.isReady()) throw RemoteException(401, null, "Chưa đăng nhập Telegram")
            TdClient.history(100)
        }
        val entries = messages.mapNotNull { message ->
            val ref = messageFile(message) ?: return@mapNotNull null
            val safeName = ref.name.replace("/", "_").ifBlank { "telegram_${ref.messageId}" }
            val key = "tg/${ref.messageId}/${ref.fileId}/${ref.size}/$safeName"
            RemoteEntry(
                key = key,
                name = ref.name,
                isDir = false,
                size = ref.size,
                lastModified = message.optLong("date", 0L) * 1000L,
            )
        }
        return RemoteListing(entries)
    }

    override fun head(key: String): Long {
        val parts = parseKey(key) ?: throw RemoteException(400, null, "Khoá Telegram không hợp lệ")
        if (parts.size > 0) return parts.size
        return runBlocking {
            val message = TdClient.getMessage(parts.messageId)
            messageFile(message ?: JSONObject())?.size ?: 0L
        }
    }

    override fun getRange(key: String, start: Long, endInclusive: Long): ByteArray {
        val parts = parseKey(key) ?: throw RemoteException(400, null, "Khoá Telegram không hợp lệ")
        if (endInclusive < start) throw RemoteException(400, null, "Khoảng byte không hợp lệ")
        val count = (endInclusive - start + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return try {
            runBlocking { TdClient.downloadRange(parts.fileId, start, count) }
        } catch (first: Throwable) {
            // Some TDLib versions don't support arbitrary partial reads; fall back to a full
            // download in the app cache and serve the requested slice from it.
            val temp = File.createTempFile("tg_range_", ".bin", TdClient.cacheDir())
            try {
                runBlocking { TdClient.downloadFull(parts.fileId, temp) {} }
                java.io.RandomAccessFile(temp, "r").use { raf ->
                    if (start >= raf.length()) return ByteArray(0)
                    val available = (raf.length() - start).coerceAtMost(count.toLong()).toInt()
                    val buffer = ByteArray(available)
                    raf.seek(start)
                    raf.readFully(buffer)
                    buffer
                }
            } finally {
                temp.delete()
            }
        }
    }

    override fun put(file: File, key: String, sha256Hex: String?, onProgress: (Long) -> Unit) {
        val name = key.trimEnd('/').substringAfterLast('/').ifBlank { file.name }
        val safeFileName = name.replace("/", "_").ifBlank { file.name }
        val stageDir = File(TdClient.cacheDir(), "tg_upload_${System.nanoTime()}")
        stageDir.mkdirs()
        val staged = File(stageDir, safeFileName)
        try {
            file.copyTo(staged, overwrite = true)
            runBlocking {
                if (!TdClient.isReady()) throw RemoteException(401, null, "Chưa đăng nhập Telegram")
                TdClient.uploadDocument(
                    path = staged.absolutePath,
                    name = safeFileName,
                    mime = mimeTypeFor(safeFileName),
                ) { uploaded, total ->
                    val value = if (total > 0) uploaded.coerceAtMost(total) else uploaded
                    onProgress(value)
                }
            }
        } finally {
            staged.delete()
            stageDir.delete()
        }
    }

    override fun delete(key: String) {
        val parts = parseKey(key) ?: throw RemoteException(400, null, "Khoá Telegram không hợp lệ")
        runBlocking { TdClient.deleteMessages(listOf(parts.messageId)) }
    }

    override fun mkdir(prefix: String) {
        throw RemoteException(
            0,
            null,
            "Telegram không hỗ trợ thư mục; tệp được lưu phẳng trong Saved Messages",
        )
    }

    override fun test(log: (String) -> Unit): Boolean {
        var ok = true
        try {
            val me = runBlocking {
                if (!TdClient.isReady()) throw RemoteException(401, null, "Chưa đăng nhập Telegram")
                TdClient.me.value ?: TdClient.refreshMe()
            }
            log("Đăng nhập: OK${me?.name?.let { " ($it)" } ?: ""}")
        } catch (t: Throwable) {
            ok = false
            log("Đăng nhập: lỗi ${t.message}")
            return false
        }
        try {
            val count = runBlocking { TdClient.history(10).size }
            log("Đọc Saved Messages: OK ($count mục)")
        } catch (t: Throwable) {
            ok = false
            log("Đọc Saved Messages: lỗi ${t.message}")
        }
        var probeId = 0L
        try {
            probeId = runBlocking { TdClient.sendTextForTest() }
            log("Ghi thử: OK")
        } catch (t: Throwable) {
            ok = false
            log("Ghi thử: lỗi ${t.message}")
        }
        if (probeId != 0L) {
            try {
                runBlocking { TdClient.deleteMessages(listOf(probeId)) }
                log("Xoá thử: OK")
            } catch (t: Throwable) {
                ok = false
                log("Xoá thử: lỗi ${t.message}")
            }
        }
        return ok
    }

    override fun close() = Unit

    private data class KeyParts(
        val messageId: Long,
        val fileId: String,
        val size: Long,
        val name: String,
    )

    private fun parseKey(key: String): KeyParts? {
        val parts = key.split("/")
        if (parts.size < 5 || parts[0] != "tg") return null
        val messageId = parts[1].toLongOrNull() ?: return null
        val fileId = parts[2].takeIf { it.isNotBlank() } ?: return null
        val size = parts[3].toLongOrNull() ?: 0L
        return KeyParts(messageId, fileId, size, parts.drop(4).joinToString("/"))
    }
}
