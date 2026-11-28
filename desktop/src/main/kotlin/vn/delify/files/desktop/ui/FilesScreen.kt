package vn.delify.files.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.delify.files.crypto.KeyVault
import vn.delify.files.desktop.FileChooser
import vn.delify.files.desktop.ImageLoader
import vn.delify.files.desktop.Library
import vn.delify.files.desktop.LocalFileOps
import vn.delify.files.desktop.RemoteSupport
import vn.delify.files.desktop.StoredConnection
import vn.delify.files.desktop.TransferCenter
import vn.delify.files.util.formatBytes
import vn.delify.files.util.formatDate
import vn.delify.files.util.humanizeError
import vn.delify.files.util.isAudioName
import vn.delify.files.util.isImageName
import vn.delify.files.util.isVideoName
import vn.delify.files.util.safeName
import java.io.File

private data class PassPrompt(
    val title: String,
    val confirmMode: Boolean,
    val onReady: (String) -> Unit,
)

private data class PreviewState(
    val title: String,
    val subtitle: String,
    val bitmap: ImageBitmap,
)

private sealed interface FilesDialog {
    data object NewFolder : FilesDialog
    data class Rename(val file: File) : FilesDialog
    data class Delete(val file: File) : FilesDialog
}

/**
 * The user's own library: folders created here, files imported into it. Nothing outside
 * [Library.root] is ever listed, so browsing never exposes the machine's file tree.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun FilesScreen(
    connections: List<StoredConnection>,
    selectedStorageId: String?,
    onSelectStorage: (String?) -> Unit,
) {
    val root = remember {
        runCatching { Library.root() }.getOrElse { File(System.getProperty("user.home"), "DeFiles") }
    }
    var currentDir by remember { mutableStateOf(root) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var listingError by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<File?>(null) }
    var dialog by remember { mutableStateOf<FilesDialog?>(null) }
    var passPrompt by remember { mutableStateOf<PassPrompt?>(null) }
    var preview by remember { mutableStateOf<PreviewState?>(null) }
    var storageMenuOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val uploadTargets = remember(connections) {
        connections.filter { RemoteSupport.isSupported(it.connection.type) }
    }
    val selectedStorage = remember(uploadTargets, selectedStorageId) {
        uploadTargets.firstOrNull { it.connection.id == selectedStorageId }
    }

    LaunchedEffect(currentDir, refreshKey) {
        loading = true
        listingError = null
        val result = withContext(Dispatchers.IO) {
            runCatching {
                currentDir.listFiles()?.sortedWith(
                    compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }),
                ) ?: emptyList()
            }
        }
        result.onSuccess { entries = it }
        result.onFailure {
            entries = emptyList()
            listingError = humanizeError(it)
        }
        loading = false
    }

    fun refresh() {
        refreshKey++
    }

    fun navigate(dir: File) {
        currentDir = if (Library.contains(root, dir)) dir else root
        selected = null
    }

    fun previewFile(file: File) {
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) { ImageLoader.fromFile(file) }
            if (bitmap == null) {
                TransferCenter.notifyError("Không đọc được ảnh ${file.name}")
            } else {
                preview = PreviewState(file.name, formatBytes(file.length()), bitmap)
            }
        }
    }

    fun openEntry(file: File) {
        when {
            file.isDirectory -> navigate(file)
            isImageName(file.name) -> previewFile(file)
            else -> scope.launch(Dispatchers.IO) {
                runCatching { RemoteSupport.openWithOs(file) }
                    .onFailure { TransferCenter.notifyError("Không mở được ${file.name}: ${humanizeError(it)}") }
            }
        }
    }

    fun importFile() {
        val source = FileChooser.pickFile("Chọn tệp để nhập vào thư viện", null) ?: return
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                runCatching { Library.copyInto(source, currentDir) }
            }
            busy = false
            result.onSuccess { copied ->
                selected = copied
                TransferCenter.notify("Đã nhập ${copied.name} vào thư viện")
                refresh()
            }.onFailure { TransferCenter.notifyError("Nhập tệp thất bại: ${humanizeError(it)}") }
        }
    }

    fun exportFile(file: File) {
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                runCatching { Library.copyInto(file, Library.exportDir()) }
            }
            busy = false
            result.onSuccess { copied ->
                TransferCenter.notify("Đã xuất ${copied.name} ra ${copied.parentFile?.absolutePath}")
            }.onFailure { TransferCenter.notifyError("Xuất tệp thất bại: ${humanizeError(it)}") }
        }
    }

    fun chooseAndUpload(stored: StoredConnection, passphrase: String?) {
        val file = selected?.takeIf { it.isFile } ?: return
        val connection = stored.connection
        scope.launch {
            busy = true
            val id = TransferCenter.begin("Đang sao lưu ${file.name}")
            val error = withContext(Dispatchers.IO) {
                runCatching {
                    val client = RemoteSupport.client(connection)
                    try {
                        RemoteSupport.upload(client, connection, file, "", passphrase) { done, total ->
                            TransferCenter.progress(id, done, total)
                        }
                    } finally {
                        client.close()
                    }
                }.exceptionOrNull()
            }
            busy = false
            if (error == null) {
                TransferCenter.success(id, "Đã sao lưu lên ${connection.name}: ${file.name}")
            } else {
                if (connection.encryptUploads && error.message?.contains("Sai mã khoá") == true) {
                    KeyVault.clear(connection.id)
                }
                TransferCenter.error(id, "Sao lưu thất bại: ${humanizeError(error)}")
            }
        }
    }

    fun startUpload(stored: StoredConnection) {
        val cached = KeyVault.get(stored.connection.id)
        if (stored.connection.encryptUploads && cached == null) {
            passPrompt = PassPrompt(
                title = "Mã khoá để mã hoá tệp tải lên",
                confirmMode = true,
            ) { passphrase ->
                KeyVault.put(stored.connection.id, passphrase)
                chooseAndUpload(stored, passphrase)
            }
        } else {
            chooseAndUpload(stored, cached)
        }
    }

    fun doZip(file: File) {
        scope.launch {
            busy = true
            val id = TransferCenter.begin("Đang nén ${file.name}")
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    LocalFileOps.zip(file) { name -> TransferCenter.note(id, "Đang nén: $name") }
                }
            }
            busy = false
            result.onSuccess { archive ->
                TransferCenter.success(id, "Đã tạo ${archive.name}")
                selected = archive
                refresh()
            }.onFailure { TransferCenter.error(id, "Nén thất bại: ${humanizeError(it)}") }
        }
    }

    fun doUnzip(file: File) {
        scope.launch {
            busy = true
            val id = TransferCenter.begin("Đang giải nén ${file.name}")
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    LocalFileOps.unzip(file) { name -> TransferCenter.note(id, "Đang giải nén: $name") }
                }
            }
            busy = false
            result.onSuccess { dest ->
                TransferCenter.success(id, "Đã giải nén vào ${dest.name}")
                navigate(dest)
            }.onFailure { TransferCenter.error(id, "Giải nén thất bại: ${humanizeError(it)}") }
        }
    }

    val file = selected
    val folders = entries.count { it.isDirectory }
    val files = entries.size - folders

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 22.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Tệp của tôi", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(2.dp))
                Text(
                    "Thư viện riêng của DeFiles — tạo thư mục, nhập tệp và sao lưu lên kho.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (loading || busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
            }
            IconButton(onClick = { refresh() }) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Làm mới")
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            val parent = currentDir.parentFile
                            if (parent != null) navigate(parent) else navigate(root)
                        },
                        enabled = currentDir.absolutePath != root.absolutePath,
                    ) {
                        Icon(Icons.Outlined.ArrowUpward, contentDescription = "Lên thư mục cha")
                    }
                    Breadcrumbs(
                        root = root,
                        currentDir = currentDir,
                        modifier = Modifier.weight(1f),
                        onNavigate = { navigate(it) },
                    )
                    Text(
                        "$folders thư mục · $files tệp",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = { dialog = FilesDialog.NewFolder }) {
                        Icon(Icons.Outlined.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Thư mục mới")
                    }
                    OutlinedButton(onClick = { importFile() }, enabled = !busy) {
                        Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Nhập tệp")
                    }
                    OutlinedButton(onClick = { file?.let { exportFile(it) } }, enabled = file?.isFile == true && !busy) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Xuất ra máy")
                    }
                    OutlinedButton(onClick = { file?.let { openEntry(it) } }, enabled = file != null) {
                        Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Mở")
                    }
                    OutlinedButton(
                        onClick = { file?.let { previewFile(it) } },
                        enabled = file != null && isImageName(file.name),
                    ) {
                        Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Xem ảnh")
                    }
                    OutlinedButton(onClick = { file?.let { dialog = FilesDialog.Rename(it) } }, enabled = file != null) {
                        Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Đổi tên")
                    }
                    OutlinedButton(onClick = { file?.let { doZip(it) } }, enabled = file != null && !busy) {
                        Icon(Icons.Outlined.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Nén")
                    }
                    OutlinedButton(
                        onClick = { file?.let { doUnzip(it) } },
                        enabled = file != null && file.extension.equals("zip", ignoreCase = true) && !busy,
                    ) {
                        Icon(Icons.Outlined.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Giải nén")
                    }
                    OutlinedButton(onClick = { file?.let { dialog = FilesDialog.Delete(it) } }, enabled = file != null) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Xoá", color = MaterialTheme.colorScheme.error)
                    }
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Sao lưu lên kho",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(10.dp))
                    Box {
                        OutlinedButton(
                            onClick = { storageMenuOpen = true },
                            enabled = uploadTargets.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Outlined.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                selectedStorage?.connection?.name ?: "Chọn kho lưu trữ",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(150.dp),
                            )
                            Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        DropdownMenu(expanded = storageMenuOpen, onDismissRequest = { storageMenuOpen = false }) {
                            uploadTargets.forEach { stored ->
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            ProviderTile(
                                                presetId = stored.presetId,
                                                fallbackText = stored.connection.name.take(2).uppercase(),
                                                colorArgb = presetColor(stored.presetId),
                                                modifier = Modifier.size(24.dp),
                                                corner = 6.dp,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(stored.connection.name)
                                        }
                                    },
                                    onClick = {
                                        onSelectStorage(stored.connection.id)
                                        storageMenuOpen = false
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        onClick = { selectedStorage?.let { startUpload(it) } },
                        enabled = selectedStorage != null && file?.isFile == true && !busy,
                    ) {
                        Text(if (file?.isFile == true) "Sao lưu ${file.name}" else "Chọn một tệp để sao lưu")
                    }
                    if (uploadTargets.isEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (connections.isEmpty()) {
                                "Chưa có kho — thêm trong mục Kho lưu trữ."
                            } else {
                                "Chưa có kho hỗ trợ desktop (Telegram chưa khả dụng)."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 36.dp, top = 10.dp, bottom = 6.dp),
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
                modifier = Modifier.width(110.dp),
            )
            Text(
                "Ngày sửa",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.width(150.dp),
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                listingError != null -> EmptyState(
                    title = "Không đọc được thư viện",
                    subtitle = listingError ?: "",
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
                !loading && entries.isEmpty() -> EmptyState(
                    title = if (currentDir == root) "Thư viện đang trống" else "Thư mục trống",
                    subtitle = "Tạo thư mục mới hoặc nhập tệp từ máy vào thư viện.",
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { dialog = FilesDialog.NewFolder }) { Text("Thư mục mới") }
                        OutlinedButton(onClick = { importFile() }) { Text("Nhập tệp") }
                    }
                }
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                ) {
                    items(entries, key = { it.absolutePath }) { entry ->
                        LibraryRow(
                            file = entry,
                            selected = selected?.absolutePath == entry.absolutePath,
                            onClick = { selected = entry },
                            onDoubleClick = { openEntry(entry) },
                        )
                    }
                    item {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Thư viện: ${currentDir.absolutePath}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 28.dp, bottom = 16.dp),
                        )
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
        FilesDialog.NewFolder -> PromptDialog(
            title = "Thư mục mới",
            label = "Tên thư mục",
            confirmLabel = "Tạo",
            validate = { value ->
                val clean = value.trim()
                when {
                    clean.isBlank() -> "Tên không được để trống"
                    clean.contains('/') || clean.contains('\\') -> "Tên không được chứa dấu / hoặc \\"
                    File(currentDir, clean).exists() -> "Đã tồn tại mục cùng tên"
                    else -> null
                }
            },
            onConfirm = { name ->
                val dir = File(currentDir, safeName(name))
                scope.launch {
                    val error = withContext(Dispatchers.IO) { runCatching { dir.mkdirs() }.exceptionOrNull() }
                    dialog = null
                    if (error == null && dir.isDirectory) {
                        TransferCenter.notify("Đã tạo thư mục ${dir.name}")
                        refresh()
                    } else {
                        TransferCenter.notifyError(
                            "Không tạo được thư mục: ${error?.let { humanizeError(it) } ?: "lỗi không xác định"}",
                        )
                    }
                }
            },
            onDismiss = { dialog = null },
        )

        is FilesDialog.Rename -> PromptDialog(
            title = "Đổi tên",
            label = "Tên mới",
            initial = active.file.name,
            confirmLabel = "Đổi tên",
            validate = { value ->
                val clean = value.trim()
                when {
                    clean.isBlank() -> "Tên không được để trống"
                    clean.contains('/') || clean.contains('\\') -> "Tên không được chứa dấu / hoặc \\"
                    clean == active.file.name -> "Tên chưa thay đổi"
                    File(active.file.parentFile, clean).exists() -> "Đã tồn tại mục cùng tên"
                    else -> null
                }
            },
            onConfirm = { name ->
                val source = active.file
                val dest = File(source.parentFile, safeName(name))
                scope.launch {
                    val error = withContext(Dispatchers.IO) {
                        runCatching {
                            if (!source.renameTo(dest)) throw java.io.IOException("Không đổi được tên")
                            dest
                        }.exceptionOrNull()
                    }
                    dialog = null
                    if (error == null) {
                        selected = dest
                        TransferCenter.notify("Đã đổi tên thành ${dest.name}")
                        refresh()
                    } else {
                        TransferCenter.notifyError("Đổi tên thất bại: ${humanizeError(error)}")
                    }
                }
            },
            onDismiss = { dialog = null },
        )

        is FilesDialog.Delete -> ConfirmDialog(
            title = "Xoá mục",
            text = "Xoá \"${active.file.name}\"${if (active.file.isDirectory) " và toàn bộ nội dung bên trong" else ""}? Hành động này không thể hoàn tác.",
            onConfirm = {
                val target = active.file
                dialog = null
                scope.launch {
                    val error = withContext(Dispatchers.IO) {
                        runCatching {
                            val ok = if (target.isDirectory) target.deleteRecursively() else target.delete()
                            if (!ok) throw java.io.IOException("Không xoá được mục")
                        }.exceptionOrNull()
                    }
                    if (error == null) {
                        if (selected?.absolutePath == target.absolutePath) selected = null
                        TransferCenter.notify("Đã xoá ${target.name}")
                        refresh()
                    } else {
                        TransferCenter.notifyError("Xoá thất bại: ${humanizeError(error)}")
                    }
                }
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
private fun LibraryRow(
    file: File,
    selected: Boolean,
    onClick: () -> Unit,
    onDoubleClick: () -> Unit,
) {
    val background = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 1.dp)
            .height(50.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .combinedClickable(onClick = onClick, onDoubleClick = onDoubleClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LeadIcon(file)
        Spacer(Modifier.width(12.dp))
        Text(
            file.name,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (file.isDirectory) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            if (file.isDirectory) "—" else formatBytes(file.length()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.width(110.dp),
        )
        Text(
            formatDate(file.lastModified()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.width(150.dp),
        )
    }
}

private fun iconFor(file: File): Pair<ImageVector, Color> = when {
    file.isDirectory -> Icons.Outlined.Folder to Color(0xFFFFC46B)
    file.extension.equals("zip", ignoreCase = true) -> Icons.Outlined.FolderZip to Color(0xFFB39DFF)
    isImageName(file.name) -> Icons.Outlined.Image to Color(0xFF5AD49A)
    isVideoName(file.name) -> Icons.Outlined.VideoFile to Color(0xFF6EA8FE)
    isAudioName(file.name) -> Icons.Outlined.AudioFile to Color(0xFFF08CC0)
    else -> Icons.Outlined.InsertDriveFile to Color(0xFF9AA7BA)
}

/** Small decoded thumbnail for images, category icon otherwise. */
@Composable
private fun LeadIcon(file: File) {
    val isImage = file.isFile && isImageName(file.name) && file.length() in 1..(8L * 1024 * 1024)
    var thumbnail by remember(file.absolutePath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(file.absolutePath, isImage) {
        if (isImage) thumbnail = withContext(Dispatchers.IO) { ImageLoader.fromFile(file) }
    }
    val bitmap = thumbnail
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)),
        )
    } else {
        val icon = iconFor(file)
        Icon(
            imageVector = icon.first,
            contentDescription = null,
            tint = icon.second,
            modifier = Modifier.size(28.dp),
        )
    }
}

/** Path inside the library: the root reads as "Thư viện", never as a disk location. */
@Composable
private fun Breadcrumbs(
    root: File,
    currentDir: File,
    modifier: Modifier = Modifier,
    onNavigate: (File) -> Unit,
) {
    val parts = remember(root, currentDir) {
        val chain = generateSequence(currentDir) { it.parentFile }.toList().asReversed()
        val start = chain.indexOfFirst { it.absolutePath == root.absolutePath }
        if (start >= 0) chain.drop(start) else chain.takeLast(1)
    }
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        parts.forEachIndexed { index, part ->
            if (index > 0) {
                Text(
                    "/",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 3.dp),
                )
            }
            TextButton(
                onClick = { onNavigate(part) },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    if (part.absolutePath == root.absolutePath) "Thư viện" else part.name,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** Brand color for a connection tile, falling back to a neutral gray. */
fun presetColor(presetId: String?): Long =
    presetId?.let { vn.delify.files.data.StoragePresets.byId(it)?.colorArgb } ?: 0xFF6D7A8A
