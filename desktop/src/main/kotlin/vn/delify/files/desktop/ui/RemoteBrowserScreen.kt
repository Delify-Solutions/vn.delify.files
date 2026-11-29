package vn.delify.files.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.delify.files.crypto.EncFile
import vn.delify.files.crypto.KeyVault
import vn.delify.files.data.RemoteEntry
import vn.delify.files.desktop.liquidGlass
import vn.delify.files.desktop.RemoteCache
import vn.delify.files.desktop.RemoteIndexClient
import vn.delify.files.data.remote.RemoteClient
import vn.delify.files.desktop.FileChooser
import vn.delify.files.desktop.ImageLoader
import vn.delify.files.desktop.RemoteSupport
import vn.delify.files.desktop.StoredConnection
import vn.delify.files.desktop.TransferCenter
import vn.delify.files.util.formatBytes
import vn.delify.files.util.formatDate
import vn.delify.files.util.humanizeError
import vn.delify.files.util.isAudioName
import vn.delify.files.util.isImageName
import vn.delify.files.util.isVideoName
import vn.delify.files.util.nameFromKey
import vn.delify.files.util.parentPrefix
import vn.delify.files.util.safeName
import java.io.File
import java.io.IOException
import java.util.Locale

private data class RemotePassPrompt(
    val title: String,
    val confirmMode: Boolean,
    val onReady: (String) -> Unit,
)

private data class RemotePreviewState(
    val title: String,
    val subtitle: String,
    val bitmap: ImageBitmap,
)

private sealed interface RemoteDialog {
    data object NewFolder : RemoteDialog
    data class Delete(val entry: RemoteEntry) : RemoteDialog
}

private const val PAGE_SIZE = 100

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun RemoteBrowserScreen(
    stored: StoredConnection,
    onBack: () -> Unit,
) {
    val connection = stored.connection
    var client by remember(connection.id) { mutableStateOf<RemoteClient?>(null) }
    var clientError by remember(connection.id) { mutableStateOf<String?>(null) }
    var prefix by remember(connection.id) { mutableStateOf("") }
    var entries by remember(connection.id) { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var nextCursor by remember(connection.id) { mutableStateOf<String?>(null) }
    var loadingMore by remember(connection.id) { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var listingError by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var dialog by remember { mutableStateOf<RemoteDialog?>(null) }
    var passPrompt by remember { mutableStateOf<RemotePassPrompt?>(null) }
    var preview by remember { mutableStateOf<RemotePreviewState?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    LaunchedEffect(connection.id) {
        clientError = null
        val result = withContext(Dispatchers.IO) {
            runCatching { RemoteSupport.client(connection) }
        }
        result.onSuccess { client = it }
        result.onFailure {
            clientError = humanizeError(it)
            loading = false
        }
    }

    DisposableEffect(connection.id) {
        onDispose { runCatching { client?.close() } }
    }

    fun sortEntries(items: List<RemoteEntry>) = items.sortedWith(
        compareBy<RemoteEntry>({ !it.isDir }, { it.name.lowercase(Locale.getDefault()) }),
    )

    LaunchedEffect(client, prefix, refreshKey) {
        val active = client ?: return@LaunchedEffect
        // A manual refresh (or a mutation that calls refresh) is authoritative and drops
        // the cache; the first open paints the cached page immediately.
        val cached = if (refreshKey == 0) RemoteCache.load(connection.id, prefix) else null
        if (cached == null && refreshKey > 0) RemoteCache.clear(connection.id)
        if (cached != null) {
            entries = sortEntries(cached.entries)
            nextCursor = cached.nextCursor
            loading = false
        }
        loading = true
        listingError = null
        if (cached == null) nextCursor = null

        // Server metadata index: paint entries another device already uploaded before
        // Telegram answers, and learn about deletions made elsewhere.
        var serverCursor = cached?.serverCursor ?: 0L
        if (RemoteIndexClient.isAvailable()) {
            val pulled = withContext(Dispatchers.IO) {
                runCatching { RemoteIndexClient.pull(connection.id, prefix, serverCursor) }.getOrNull()
            }
            if (pulled != null && pulled.entries.isNotEmpty()) {
                val deletedKeys = pulled.entries.filter { it.deleted }.mapTo(HashSet()) { it.key }
                val base = entries.filterNot { it.key in deletedKeys }
                val known = base.mapTo(HashSet()) { it.key }
                val upserts = pulled.entries
                    .filterNot { it.deleted }
                    .map(RemoteIndexClient::toRemoteEntry)
                    .filterNot { it.key in known }
                entries = sortEntries(base + upserts)
                serverCursor = pulled.cursor
                RemoteCache.save(connection.id, prefix, entries, nextCursor ?: cached?.nextCursor, serverCursor)
            }
        }
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val paged = active.listPage(prefix, null, PAGE_SIZE)
                if (paged != null) paged to true
                else vn.delify.files.data.remote.RemotePage(active.list(prefix).entries) to false
            }
        }
        result.onSuccess { (page, paged) ->
            val known = entries.mapTo(HashSet()) { it.key }
            val merged = sortEntries(entries + page.entries.filterNot { it.key in known })
            entries = merged
            nextCursor = page.nextCursor
            if (paged) {
                val pushed = withContext(Dispatchers.IO) {
                    runCatching {
                        RemoteIndexClient.push(
                            connection.id,
                            prefix,
                            page.entries.map(RemoteIndexClient::toIndexEntry),
                            emptyList(),
                        )
                    }.getOrNull()
                }
                if (pushed != null) serverCursor = pushed
                RemoteCache.save(connection.id, prefix, merged, page.nextCursor, serverCursor)
            }
        }
        result.onFailure {
            if (cached == null) {
                entries = emptyList()
                nextCursor = null
            }
            listingError = humanizeError(it)
        }
        loading = false
    }

    fun loadMore() {
        val active = client ?: return
        val cursor = nextCursor ?: return
        if (loadingMore) return
        scope.launch {
            loadingMore = true
            val result = withContext(Dispatchers.IO) {
                runCatching { active.listPage(prefix, cursor, PAGE_SIZE) }
            }
            result.onSuccess { page ->
                if (page == null) {
                    nextCursor = null
                } else {
                    val known = entries.mapTo(HashSet()) { it.key }
                    val appended = page.entries.filterNot { it.key in known }
                    entries = sortEntries(entries + appended)
                    nextCursor = page.nextCursor
                    RemoteCache.save(connection.id, prefix, entries, nextCursor)
                }
            }.onFailure {
                TransferCenter.notifyError("Không tải thêm được: ${humanizeError(it)}")
            }
            loadingMore = false
        }
    }

    fun refresh() {
        refreshKey++
    }

    fun requirePassphrase(
        entry: RemoteEntry,
        title: String,
        confirmMode: Boolean,
        onReady: (String) -> Unit,
    ) {
        fun attempt(passphrase: String) {
            val active = client
            if (active == null) {
                TransferCenter.notifyError("Chưa kết nối được kho lưu trữ")
                return
            }
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching { EncFile.checkPassphrase(active, entry.key, passphrase) }.getOrDefault(false)
                }
                if (ok) {
                    KeyVault.put(connection.id, passphrase)
                    onReady(passphrase)
                } else {
                    KeyVault.clear(connection.id)
                    TransferCenter.notifyError("Sai mã khoá, vui lòng thử lại")
                    passPrompt = RemotePassPrompt(title, confirmMode) { attempt(it) }
                }
            }
        }

        val cached = KeyVault.get(connection.id)
        if (cached != null) attempt(cached) else passPrompt = RemotePassPrompt(title, confirmMode) { attempt(it) }
    }

    fun startUpload() {
        val file = FileChooser.pickFile("Chọn tệp để tải lên ${connection.name}", null) ?: return

        fun run(passphrase: String?) {
            val active = client ?: return
            scope.launch {
                busy = true
                val id = TransferCenter.begin("Đang tải lên ${file.name}")
                val error = withContext(Dispatchers.IO) {
                    runCatching {
                        RemoteSupport.upload(active, connection, file, prefix, passphrase) { done, total ->
                            TransferCenter.progress(id, done, total)
                        }
                    }.exceptionOrNull()
                }
                busy = false
                if (error == null) {
                    TransferCenter.success(id, "Đã tải lên ${file.name}")
                    refresh()
                } else {
                    if (connection.encryptUploads && error.message?.contains("Sai mã khoá") == true) {
                        KeyVault.clear(connection.id)
                    }
                    TransferCenter.error(id, "Tải lên thất bại: ${humanizeError(error)}")
                }
            }
        }

        if (!connection.encryptUploads) {
            run(null)
        } else {
            val cached = KeyVault.get(connection.id)
            if (cached != null) {
                run(cached)
            } else {
                passPrompt = RemotePassPrompt("Mã khoá để mã hoá tệp tải lên", confirmMode = true) { passphrase ->
                    KeyVault.put(connection.id, passphrase)
                    run(passphrase)
                }
            }
        }
    }

    fun createFolder(name: String) {
        val active = client ?: return
        val dirKey = buildString {
            append(prefix)
            if (isNotEmpty() && !endsWith("/")) append('/')
            append(safeName(name))
            append('/')
        }
        scope.launch {
            busy = true
            val id = TransferCenter.begin("Đang tạo thư mục $name")
            val error = withContext(Dispatchers.IO) {
                runCatching { active.mkdir(dirKey) }.exceptionOrNull()
            }
            busy = false
            if (error == null) {
                TransferCenter.success(id, "Đã tạo thư mục $name")
                refresh()
            } else {
                TransferCenter.error(id, "Không tạo được thư mục: ${humanizeError(error)}")
            }
        }
    }

    fun download(entry: RemoteEntry) {
        val active = client ?: return
        val directory = FileChooser.pickDirectory("Chọn thư mục lưu tệp", null) ?: return
        val fileName = RemoteSupport.downloadFileName(entry.key)

        fun run(passphrase: String?) {
            val dest = RemoteSupport.uniqueFile(directory, fileName)
            scope.launch {
                busy = true
                val id = TransferCenter.begin("Đang tải ${dest.name}")
                val error = withContext(Dispatchers.IO) {
                    runCatching {
                        RemoteSupport.materialize(active, entry.key, entry.size, dest, passphrase) { done, total ->
                            TransferCenter.progress(id, done, total)
                        }
                    }.exceptionOrNull()
                }
                busy = false
                if (error == null) {
                    TransferCenter.success(id, "Đã tải ${dest.name} vào ${directory.absolutePath}")
                } else {
                    dest.delete()
                    if (EncFile.isEncrypted(entry.key)) KeyVault.clear(connection.id)
                    TransferCenter.error(id, "Tải xuống thất bại: ${humanizeError(error)}")
                }
            }
        }

        if (EncFile.isEncrypted(entry.key)) {
            requirePassphrase(entry, "Mã khoá để giải mã tệp", confirmMode = false) { run(it) }
        } else {
            run(null)
        }
    }

    fun previewImage(entry: RemoteEntry) {
        val active = client ?: return
        val plainName = EncFile.displayName(entry.key).ifBlank { nameFromKey(entry.key) }
        val encrypted = EncFile.isEncrypted(entry.key)

        fun run(passphrase: String?) {
            scope.launch {
                busy = true
                val id = TransferCenter.begin("Đang mở $plainName")
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = if (encrypted) {
                            requireNotNull(passphrase) { "Cần mã khoá để giải mã tệp" }
                            EncFile.decryptToBytes(active, entry.key, passphrase)
                        } else {
                            RemoteSupport.readBytes(active, entry.key, entry.size, MAX_PREVIEW_BYTES) { done, total ->
                                TransferCenter.progress(id, done, total)
                            }
                        }
                        ImageLoader.fromBytes(bytes)
                    }
                }
                busy = false
                result.onSuccess { bitmap ->
                    if (bitmap == null) {
                        TransferCenter.notifyError("Không đọc được ảnh $plainName")
                    } else {
                        TransferCenter.clear()
                        preview = RemotePreviewState(
                            title = plainName,
                            subtitle = buildString {
                                append(formatBytes(entry.size))
                                if (encrypted) append(" · đã giải mã")
                            },
                            bitmap = bitmap,
                        )
                    }
                }.onFailure {
                    if (encrypted) KeyVault.clear(connection.id)
                    TransferCenter.error(id, "Không xem được ảnh: ${humanizeError(it)}")
                }
            }
        }

        if (encrypted) {
            requirePassphrase(entry, "Mã khoá để xem ảnh", confirmMode = false) { run(it) }
        } else {
            run(null)
        }
    }

    fun openTemporary(entry: RemoteEntry) {
        val active = client ?: return
        val plainName = EncFile.displayName(entry.key).ifBlank { nameFromKey(entry.key) }
        val encrypted = EncFile.isEncrypted(entry.key)

        fun run(passphrase: String?) {
            scope.launch {
                busy = true
                val id = TransferCenter.begin("Đang chuẩn bị $plainName")
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val temp = RemoteSupport.createTemp(plainName)
                        RemoteSupport.materialize(active, entry.key, entry.size, temp, passphrase) { done, total ->
                            TransferCenter.progress(id, done, total)
                        }
                        temp
                    }
                }
                busy = false
                result.onSuccess { temp ->
                    TransferCenter.success(id, "Đang mở ${temp.name} bằng ứng dụng mặc định")
                    runCatching { RemoteSupport.openWithOs(temp) }
                        .onFailure { TransferCenter.notifyError("Không mở được tệp: ${humanizeError(it)}") }
                }.onFailure {
                    if (encrypted) KeyVault.clear(connection.id)
                    TransferCenter.error(id, "Không mở được tệp: ${humanizeError(it)}")
                }
            }
        }

        if (encrypted) {
            requirePassphrase(entry, "Mã khoá để giải mã tệp", confirmMode = false) { run(it) }
        } else {
            run(null)
        }
    }

    fun deleteEntry(entry: RemoteEntry) {
        val active = client ?: return
        scope.launch {
            busy = true
            val id = TransferCenter.begin("Đang xoá ${nameFromKey(entry.key)}")
            val error = withContext(Dispatchers.IO) {
                runCatching {
                    if (entry.isDir) {
                        RemoteSupport.deleteTree(active, entry.key) { key ->
                            TransferCenter.note(id, "Đang xoá: ${nameFromKey(key)}")
                        }
                    } else {
                        active.delete(entry.key)
                    }
                }.exceptionOrNull()
            }
            busy = false
            if (error == null) {
                TransferCenter.success(id, "Đã xoá ${nameFromKey(entry.key)}")
                scope.launch(Dispatchers.IO) {
                    runCatching { RemoteIndexClient.push(connection.id, prefix, emptyList(), listOf(entry.key)) }
                }
                refresh()
            } else {
                TransferCenter.error(id, "Xoá thất bại: ${humanizeError(error)}")
            }
        }
    }

    fun openEntry(entry: RemoteEntry) {
        if (entry.isDir) {
            prefix = if (entry.key.endsWith("/")) entry.key else entry.key + "/"
            return
        }
        val plainName = EncFile.displayName(entry.key).ifBlank { nameFromKey(entry.key) }
        if (isImageName(plainName)) previewImage(entry) else openTemporary(entry)
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Outlined.ArrowBack, contentDescription = "Quay lại")
                }
                Spacer(Modifier.width(4.dp))
                ProviderTile(
                    presetId = stored.presetId,
                    fallbackText = connection.name.take(2).uppercase(),
                    colorArgb = presetColor(stored.presetId),
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            connection.name,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(8.dp))
                        TypeBadge(connection.type)
                        if (connection.encryptUploads) {
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                Icons.Outlined.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                "Mã hoá",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                    Text(
                        connection.endpoint.ifBlank { "S3 · ${connection.bucket}" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (loading) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                }
                IconButton(onClick = { refresh() }) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Làm mới")
                }
            }
            Spacer(Modifier.height(12.dp))
            Surface(
                color = Color.Transparent,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().liquidGlass(14.dp),
            ) {
                Column(Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                prefix = parentPrefix(prefix)
                                refresh()
                            },
                            enabled = prefix.isNotEmpty(),
                        ) {
                            Icon(Icons.Outlined.ArrowUpward, contentDescription = "Lên thư mục cha")
                        }
                        RemoteBreadcrumbs(
                            prefix = prefix,
                            modifier = Modifier.weight(1f),
                            onNavigate = {
                                prefix = it
                                refresh()
                            },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = { dialog = RemoteDialog.NewFolder }, enabled = client != null && !busy) {
                            Icon(Icons.Outlined.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Thư mục mới")
                        }
                        OutlinedButton(onClick = { startUpload() }, enabled = client != null && !busy) {
                            Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Tải tệp lên")
                        }
                        Text(
                            if (busy) "Đang xử lý…" else "Nháy đúp để mở mục · .enc cần mã khoá",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 36.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(36.dp))
            Text(
                "Tên",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                "Kích thước",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.width(100.dp),
            )
            Text(
                "Ngày sửa",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.width(136.dp),
            )
            Spacer(Modifier.width(128.dp))
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                clientError != null -> EmptyState(
                    title = "Không tạo được kết nối",
                    subtitle = clientError ?: "",
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
                listingError != null -> EmptyState(
                    title = "Không đọc được thư mục",
                    subtitle = listingError ?: "",
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
                !loading && entries.isEmpty() -> EmptyState(
                    title = "Thư mục trống",
                    subtitle = "Tải tệp lên hoặc tạo thư mục mới trong kho này.",
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                ) {
                    items(entries, key = { (if (it.isDir) "d:" else "f:") + it.key }) { entry ->
                        RemoteEntryRow(
                            entry = entry,
                            onOpen = { openEntry(entry) },
                            onDownload = { download(entry) },
                            onPreview = { previewImage(entry) },
                            onOpenTemp = { openTemporary(entry) },
                            onDelete = { dialog = RemoteDialog.Delete(entry) },
                            enabled = !busy,
                        )
                    }
                    item {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${entries.count { it.isDir }} thư mục · ${entries.count { !it.isDir }} tệp",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (nextCursor != null) {
                                if (loadingMore) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                }
                                OutlinedButton(onClick = { loadMore() }, enabled = !loadingMore) {
                                    Text("Tải thêm")
                                }
                            }
                        }
                    }
                }
            }
            VerticalScrollbar(
                adapter = rememberScrollbarAdapter(listState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
            )
        }
    }

    when (val active = dialog) {
        RemoteDialog.NewFolder -> PromptDialog(
            title = "Thư mục mới trên ${connection.name}",
            label = "Tên thư mục",
            confirmLabel = "Tạo",
            validate = { value ->
                when {
                    value.isBlank() -> "Tên không được để trống"
                    value.contains('/') || value.contains('\\') -> "Tên không được chứa dấu / hoặc \\"
                    else -> null
                }
            },
            onConfirm = { name ->
                dialog = null
                createFolder(name)
            },
            onDismiss = { dialog = null },
        )

        is RemoteDialog.Delete -> ConfirmDialog(
            title = "Xoá mục trên kho",
            text = if (active.entry.isDir) {
                "Xoá thư mục \"${nameFromKey(active.entry.key)}\" và toàn bộ tệp bên trong? Hành động này không thể hoàn tác."
            } else {
                "Xoá tệp \"${nameFromKey(active.entry.key)}\" khỏi kho lưu trữ? Hành động này không thể hoàn tác."
            },
            onConfirm = {
                val entry = active.entry
                dialog = null
                deleteEntry(entry)
            },
            onDismiss = { dialog = null },
        )

        null -> Unit
    }

    passPrompt?.let { prompt ->
        PassphraseDialog(
            title = prompt.title,
            confirmMode = prompt.confirmMode,
            onSubmit = { passphrase ->
                passPrompt = null
                prompt.onReady(passphrase)
            },
            onDismiss = { passPrompt = null },
        )
    }

    preview?.let { state ->
        ImagePreviewDialog(
            title = state.title,
            subtitle = state.subtitle,
            bitmap = state.bitmap,
            onDismiss = { preview = null },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RemoteEntryRow(
    entry: RemoteEntry,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onPreview: () -> Unit,
    onOpenTemp: () -> Unit,
    onDelete: () -> Unit,
    enabled: Boolean,
) {
    val plainName = if (EncFile.isEncrypted(entry.key)) {
        EncFile.displayName(entry.key).ifBlank { nameFromKey(entry.key) }
    } else {
        entry.name.ifBlank { nameFromKey(entry.key) }
    }
    val encrypted = EncFile.isEncrypted(entry.key)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(46.dp)
            .clip(RoundedCornerShape(9.dp))
            .combinedClickable(onClick = {}, onDoubleClick = onOpen)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = remoteIcon(entry, plainName)
        Icon(
            imageVector = icon.first,
            contentDescription = null,
            tint = icon.second,
            modifier = Modifier.size(26.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            plainName,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (entry.isDir) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (encrypted) {
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Outlined.Lock,
                contentDescription = "Tệp mã hoá",
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(13.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            if (entry.isDir || entry.size <= 0) "—" else formatBytes(entry.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.width(100.dp),
        )
        Text(
            formatDate(entry.lastModified),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.width(136.dp),
        )
        if (!entry.isDir) {
            SmallIconButton(Icons.Outlined.Download, "Tải xuống $plainName", enabled, onDownload)
            if (isImageName(plainName)) {
                SmallIconButton(Icons.Outlined.Visibility, "Xem ảnh $plainName", enabled, onPreview)
            } else {
                Spacer(Modifier.width(32.dp))
            }
            SmallIconButton(Icons.Outlined.OpenInNew, "Mở $plainName", enabled, onOpenTemp)
        } else {
            Spacer(Modifier.width(96.dp))
        }
        SmallIconButton(Icons.Outlined.Delete, "Xoá $plainName", enabled, onDelete, danger = true)
    }
}

@Composable
private fun SmallIconButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(32.dp)) {
        Icon(
            icon,
            contentDescription = description,
            modifier = Modifier.size(17.dp),
            tint = when {
                !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                danger -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

private fun remoteIcon(entry: RemoteEntry, plainName: String): Pair<ImageVector, Color> = when {
    entry.isDir -> Icons.Outlined.Folder to Color(0xFFFFC46B)
    isImageName(plainName) -> Icons.Outlined.Image to Color(0xFF5AD49A)
    isVideoName(plainName) -> Icons.Outlined.VideoFile to Color(0xFF6EA8FE)
    isAudioName(plainName) -> Icons.Outlined.AudioFile to Color(0xFFF08CC0)
    else -> Icons.Outlined.InsertDriveFile to Color(0xFF9AA7BA)
}

@Composable
private fun RemoteBreadcrumbs(
    prefix: String,
    modifier: Modifier = Modifier,
    onNavigate: (String) -> Unit,
) {
    val segments = remember(prefix) {
        prefix.trimEnd('/').split('/').filter { it.isNotEmpty() }
    }
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = { onNavigate("") },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(if (prefix.isEmpty()) "Gốc" else "Gốc", style = MaterialTheme.typography.bodySmall)
        }
        var accumulated = ""
        segments.forEach { segment ->
            accumulated += "$segment/"
            Text(
                "/",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 3.dp),
            )
            val target = accumulated
            TextButton(
                onClick = { onNavigate(target) },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(segment, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
        }
    }
}

private const val MAX_PREVIEW_BYTES = 96L * 1024 * 1024
