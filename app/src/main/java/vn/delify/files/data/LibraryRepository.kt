package vn.delify.files.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import vn.delify.files.crypto.EncFile
import vn.delify.files.data.remote.RemoteFactory
import vn.delify.files.util.mimeTypeFor
import vn.delify.files.util.safeName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

object LibraryRepository {

    suspend fun importOne(
        context: Context,
        uri: Uri,
        folderId: String,
        target: Connection?,
        passphrase: String?,
        onProgress: (Long, Long) -> Unit,
    ): LibraryItem = withContext(Dispatchers.IO) {
        val name = queryName(context, uri)?.let(::safeName)?.ifBlank { null }
            ?: "tep_${System.currentTimeMillis()}"
        val mime = context.contentResolver.getType(uri) ?: mimeTypeFor(name)
        val cacheCopy = File(context.cacheDir, "lib_${UUID.randomUUID()}_$name")
        copyUri(context, uri, cacheCopy, onProgress)
        try {
            if (target == null) {
                val dest = File(LibraryStore.dir(), "${UUID.randomUUID()}_$name")
                cacheCopy.copyTo(dest, overwrite = true)
                val item = LibraryItem(
                    id = UUID.randomUUID().toString(),
                    folderId = folderId,
                    name = name,
                    source = LibrarySource.DEVICE,
                    localPath = dest.absolutePath,
                    size = dest.length(),
                    lastModified = System.currentTimeMillis(),
                    mime = mime,
                    addedAt = System.currentTimeMillis(),
                )
                LibraryStore.addItem(item)
                item
            } else {
                val client = RemoteFactory.create(target)
                try {
                    var key = name
                    var encrypted = false
                    if (target.encryptUploads) {
                        val pass = passphrase ?: throw IllegalStateException("Cần mã khoá để mã hoá tệp")
                        val encTemp = File(context.cacheDir, "lib_enc_${UUID.randomUUID()}.tmp")
                        try {
                            val result = EncFile.encryptFile(cacheCopy, pass, encTemp) { done ->
                                onProgress(done, cacheCopy.length())
                            }
                            key = EncFile.encryptedKey(name)
                            encrypted = true
                            client.put(result.file, key, result.sha256Hex) { done ->
                                onProgress(done, result.encryptedSize)
                            }
                        } finally {
                            encTemp.delete()
                        }
                    } else {
                        client.put(cacheCopy, key, null) { done ->
                            onProgress(done, cacheCopy.length())
                        }
                    }
                    val item = LibraryItem(
                        id = UUID.randomUUID().toString(),
                        folderId = folderId,
                        name = name,
                        source = target.type.asLibrarySource(),
                        connectionId = target.id,
                        remoteKey = key,
                        size = cacheCopy.length(),
                        lastModified = System.currentTimeMillis(),
                        mime = mime,
                        encrypted = encrypted,
                        addedAt = System.currentTimeMillis(),
                    )
                    LibraryStore.addItem(item)
                    item
                } finally {
                    client.close()
                }
            }
        } finally {
            cacheCopy.delete()
        }
    }

    fun addRemoteReference(connection: Connection, entry: RemoteEntry, folderId: String): LibraryItem? {
        if (entry.isDir) return null
        LibraryStore.findRemoteItem(connection.id, entry.key)?.let { return it }
        val encrypted = EncFile.isEncrypted(entry.key)
        val name = if (encrypted) EncFile.displayName(entry.key) else entry.name
        val item = LibraryItem(
            id = UUID.randomUUID().toString(),
            folderId = folderId,
            name = name.ifBlank { entry.key.substringAfterLast('/') },
            source = connection.type.asLibrarySource(),
            connectionId = connection.id,
            remoteKey = entry.key,
            size = entry.size,
            lastModified = entry.lastModified,
            mime = mimeTypeFor(name),
            encrypted = encrypted,
            addedAt = System.currentTimeMillis(),
        )
        LibraryStore.addItem(item)
        return item
    }

    suspend fun downloadToCache(
        context: Context,
        item: LibraryItem,
        passphrase: String?,
        onProgress: (Long) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val connection = item.connectionId?.let { ConnectionStore.get(it) }
            ?: throw IllegalStateException("Mất kết nối của tệp")
        val key = item.remoteKey ?: throw IllegalStateException("Tệp không có khoá từ xa")
        val client = RemoteFactory.create(connection)
        try {
            val dest = File(context.cacheDir, "open_${UUID.randomUUID()}_${safeName(item.name)}")
            if (item.encrypted) {
                val pass = passphrase ?: throw IllegalStateException("Cần mã khoá")
                EncFile.decryptToFile(client, key, pass, dest) { onProgress(it) }
            } else {
                val size = runCatching { client.head(key) }.getOrDefault(item.size)
                var offset = 0L
                dest.outputStream().use { out ->
                    while (size <= 0 || offset < size) {
                        val end = if (size > 0) (offset + 1024 * 1024 - 1).coerceAtMost(size - 1) else offset + 1024 * 1024 - 1
                        val chunk = client.getRange(key, offset, end)
                        if (chunk.isEmpty()) break
                        out.write(chunk)
                        offset += chunk.size
                        onProgress(offset)
                        if (size <= 0 || chunk.size < 1024 * 1024) break
                    }
                }
            }
            dest
        } finally {
            client.close()
        }
    }

    fun openLocal(context: Context, item: LibraryItem) {
        val path = item.localPath ?: return
        val file = File(path)
        if (!file.exists()) throw IllegalStateException("Tệp không còn tồn tại")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, item.mime.ifBlank { mimeTypeFor(item.name) })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, item.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun openCached(context: Context, file: File, mime: String, title: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime.ifBlank { mimeTypeFor(title) })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun copyUri(context: Context, uri: Uri, dest: File, onProgress: (Long, Long) -> Unit) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Không mở được tệp đã chọn")
        val total = querySize(context, uri)
        input.use { source ->
            dest.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    done += read
                    onProgress(done, if (total > 0) total else done)
                }
            }
        }
    }

    private fun queryName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                }
        }.getOrNull()
    }

    private fun querySize(context: Context, uri: Uri): Long {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else 0L
                    } else 0L
                } ?: 0L
        }.getOrDefault(0L)
    }
}
