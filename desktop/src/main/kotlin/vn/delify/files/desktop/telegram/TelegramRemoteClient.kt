package vn.delify.files.desktop.telegram

import kotlinx.coroutines.runBlocking
import vn.delify.files.data.Connection
import vn.delify.files.data.RemoteEntry
import vn.delify.files.data.RemoteListing
import vn.delify.files.data.remote.RemoteClient
import vn.delify.files.data.remote.RemotePage
import vn.delify.files.data.remote.RemoteException
import vn.delify.files.util.mimeTypeFor
import java.io.File

/**
 * Telegram storage backend for the desktop app: files are documents in Saved Messages.
 *
 * Keys look like `tg/<messageId>/<fileId>/<size>/<name>`; there are no folders, matching
 * the Android client and the Telegram model.
 */
class TelegramRemoteClient(override val connection: Connection) : RemoteClient {

    private fun requireReady() {
        TdSession.start()
        if (!TdSession.isReady()) throw RemoteException(401, null, "Chưa đăng nhập Telegram")
    }

    override fun list(prefix: String): RemoteListing {
        val page = listPage(prefix, null, PAGE_SIZE)
        return RemoteListing(page.entries, truncated = page.hasMore)
    }

    /**
     * One page of Saved Messages, newest first. [cursor] is the oldest message id already
     * shown; paging avoids pulling the whole history into memory on open.
     */
    override fun listPage(prefix: String, cursor: String?, limit: Int): RemotePage {
        requireReady()
        val before = cursor?.toLongOrNull() ?: 0L
        val messages = runBlocking { TdSession.historyBefore(before, limit) }
        val entries = messages.mapNotNull { message ->
            val ref = messageFile(message) ?: return@mapNotNull null
            val safeName = ref.name.replace("/", "_").ifBlank { "telegram_${ref.messageId}" }
            RemoteEntry(
                key = "tg/${ref.messageId}/${ref.fileId}/${ref.size}/$safeName",
                name = ref.name,
                isDir = false,
                size = ref.size,
                lastModified = message.optLong("date", 0L) * 1000L,
            )
        }
        val oldest = messages.minOfOrNull { message ->
            message.optString("id").toLongOrNull() ?: message.optLong("id", 0L)
        } ?: 0L
        val next = if (messages.size >= limit && oldest > 0L) oldest.toString() else null
        return RemotePage(entries, next)
    }

    override fun head(key: String): Long {
        val parts = parseKey(key) ?: throw RemoteException(400, null, "Khoá Telegram không hợp lệ")
        if (parts.size > 0) return parts.size
        requireReady()
        return runBlocking {
            messageFile(TdSession.getMessage(parts.messageId) ?: org.json.JSONObject())?.size ?: 0L
        }
    }

    override fun getRange(key: String, start: Long, endInclusive: Long): ByteArray {
        val parts = parseKey(key) ?: throw RemoteException(400, null, "Khoá Telegram không hợp lệ")
        if (endInclusive < start) throw RemoteException(400, null, "Khoảng byte không hợp lệ")
        requireReady()
        val count = (endInclusive - start + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return try {
            runBlocking { TdSession.downloadRange(parts.fileId, start, count) }
        } catch (first: Throwable) {
            // Older TDLib builds reject partial reads; fall back to a full download.
            val temp = File.createTempFile("tg_range_", ".bin", TdSession.cacheDir())
            try {
                runBlocking { TdSession.downloadFull(parts.fileId, temp) {} }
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
        val stageDir = File(TdSession.cacheDir(), "tg_upload_${System.nanoTime()}")
        stageDir.mkdirs()
        val staged = File(stageDir, safeFileName)
        try {
            file.copyTo(staged, overwrite = true)
            requireReady()
            runBlocking {
                TdSession.uploadDocument(
                    path = staged.absolutePath,
                    name = safeFileName,
                    mime = mimeTypeFor(safeFileName),
                ) { uploaded, total ->
                    onProgress(if (total > 0) uploaded.coerceAtMost(total) else uploaded)
                }
            }
        } finally {
            staged.delete()
            stageDir.delete()
        }
    }

    override fun delete(key: String) {
        val parts = parseKey(key) ?: throw RemoteException(400, null, "Khoá Telegram không hợp lệ")
        requireReady()
        runBlocking { TdSession.deleteMessages(listOf(parts.messageId)) }
    }

    override fun mkdir(prefix: String) {
        throw RemoteException(0, null, "Telegram không hỗ trợ thư mục; tệp lưu phẳng trong Saved Messages")
    }

    override fun test(log: (String) -> Unit): Boolean {
        var ok = true
        try {
            TdSession.start()
            val me = runBlocking {
                if (!TdSession.isReady()) throw RemoteException(401, null, "Chưa đăng nhập Telegram")
                TdSession.me.value ?: TdSession.refreshMe()
            }
            log("Đăng nhập: OK${me?.name?.let { " ($it)" } ?: ""}")
        } catch (t: Throwable) {
            log("Đăng nhập: lỗi ${t.message}")
            return false
        }
        try {
            val count = runBlocking { TdSession.history(10).size }
            log("Đọc Saved Messages: OK ($count mục)")
        } catch (t: Throwable) {
            ok = false
            log("Đọc Saved Messages: lỗi ${t.message}")
        }
        var probeId = 0L
        try {
            probeId = runBlocking { TdSession.sendProbeMessage() }
            log("Ghi thử: OK")
        } catch (t: Throwable) {
            ok = false
            log("Ghi thử: lỗi ${t.message}")
        }
        if (probeId != 0L) {
            try {
                runBlocking { TdSession.deleteMessages(listOf(probeId)) }
                log("Xoá thử: OK")
            } catch (t: Throwable) {
                ok = false
                log("Xoá thử: lỗi ${t.message}")
            }
        }
        return ok
    }

    override fun close() = Unit

    private companion object {
        const val PAGE_SIZE = 100
    }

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
