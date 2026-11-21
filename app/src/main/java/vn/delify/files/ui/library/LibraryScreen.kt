package vn.delify.files.ui.library

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.delify.files.crypto.EncFile
import vn.delify.files.crypto.KeyVault
import vn.delify.files.data.Connection
import vn.delify.files.data.ConnectionStore
import vn.delify.files.data.LibraryFolder
import vn.delify.files.data.LibraryItem
import vn.delify.files.data.LibraryRepository
import vn.delify.files.data.LibrarySource
import vn.delify.files.data.LibraryStore
import vn.delify.files.data.ProviderType
import vn.delify.files.data.TransferDirection
import vn.delify.files.data.TransferManager
import vn.delify.files.data.remote.RemoteFactory
import vn.delify.files.ui.PassphraseGate
import vn.delify.files.util.formatBytes
import vn.delify.files.util.formatDate
import vn.delify.files.util.humanizeError
import vn.delify.files.util.isAudioName
import vn.delify.files.util.isImageName
import vn.delify.files.util.isVideoName
import vn.delify.files.util.mimeTypeFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    snackbar: (String) -> Unit,
    onPreviewRemote: (connectionId: String, key: String, isVideo: Boolean) -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { LibraryStore.init(context) }
    val folders by LibraryStore.folders.collectAsStateWithLifecycle()
    val items by LibraryStore.items.collectAsStateWithLifecycle()
    val connections by ConnectionStore.connections.collectAsStateWithLifecycle()

    var currentFolderId by rememberSaveable { mutableStateOf(LibraryStore.ROOT_ID) }
    if (folders.none { it.id == currentFolderId }) {
        currentFolderId = LibraryStore.ROOT_ID
    }
    var searchMode by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var showNewFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    val selectedFolders = remember { mutableStateListOf<String>() }
    val selectedItems = remember { mutableStateListOf<String>() }
    val selectionMode = selectedFolders.isNotEmpty() || selectedItems.isNotEmpty()

    var showMove by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

    var pendingUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var showDestination by remember { mutableStateOf(false) }
    var destFolderId by remember { mutableStateOf(LibraryStore.ROOT_ID) }
    var destTarget by remember { mutableStateOf<Connection?>(null) }
    var showDestPicker by remember { mutableStateOf(false) }
    var showTargetPicker by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val currentFolder = folders.firstOrNull { it.id == currentFolderId }
        ?: folders.firstOrNull { it.id == LibraryStore.ROOT_ID }
    val path = LibraryStore.path(currentFolderId)

    val searching = searchMode && query.isNotBlank()
    val normalizedQuery = query.trim().lowercase()
    val visibleFolders = if (searching) {
        folders.filter { it.id != LibraryStore.ROOT_ID && it.name.lowercase().contains(normalizedQuery) }
            .sortedBy { it.name.lowercase() }
    } else {
        folders.filter { it.parentId == currentFolderId && it.id != LibraryStore.ROOT_ID }
            .sortedBy { it.name.lowercase() }
    }
    val visibleItems = if (searching) {
        items.filter { it.name.lowercase().contains(normalizedQuery) }
            .sortedBy { it.name.lowercase() }
    } else {
        items.filter { it.folderId == currentFolderId }
            .sortedBy { it.name.lowercase() }
    }

    fun clearSelection() {
        selectedFolders.clear()
        selectedItems.clear()
    }

    BackHandler(enabled = selectionMode) { clearSelection() }
    BackHandler(enabled = !selectionMode && currentFolderId != LibraryStore.ROOT_ID) {
        currentFolderId = currentFolder?.parentId?.takeIf { it.isNotBlank() } ?: LibraryStore.ROOT_ID
    }

    fun openItem(item: LibraryItem) {
        if (item.source == LibrarySource.DEVICE) {
            runCatching { LibraryRepository.openLocal(context, item) }
                .onFailure { snackbar("Không mở được tệp: ${humanizeError(it)}") }
            return
        }
        val conn = item.connectionId?.let { ConnectionStore.get(it) }
        if (conn == null) {
            snackbar("Mất kết nối của tệp")
            return
        }
        val key = item.remoteKey ?: return
        scope.launch {
            var pass: String? = null
            try {
                if (item.encrypted) {
                    pass = KeyVault.get(conn.id) ?: PassphraseGate.ask(conn.name, "Nhập mã khoá để xem tệp")
                        ?.also { KeyVault.put(conn.id, it) }
                    if (pass == null) return@launch
                    val passValue = pass ?: return@launch
                    val ok = withContext(Dispatchers.IO) {
                        val client = RemoteFactory.create(conn)
                        try {
                            EncFile.checkPassphrase(client, key, passValue)
                        } finally {
                            client.close()
                        }
                    }
                    if (!ok) {
                        KeyVault.clear(conn.id)
                        snackbar("Sai mã khoá")
                        return@launch
                    }
                }
                if (isImageName(item.name) || isVideoName(item.name)) {
                    onPreviewRemote(conn.id, key, isVideoName(item.name))
                    return@launch
                }
                val transfer = TransferManager.add(item.name, TransferDirection.DOWNLOAD, item.size)
                val file = LibraryRepository.downloadToCache(context, item, pass) { done ->
                    TransferManager.progress(transfer, done)
                }
                TransferManager.finish(transfer)
                LibraryRepository.openCached(context, file, item.mime, item.name)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                snackbar("Không mở được tệp: ${humanizeError(t)}")
            }
        }
    }

    fun startUpload() {
        val target = destTarget
        val folderId = destFolderId
        val uris = pendingUris
        if (uris.isEmpty()) return
        showDestination = false
        uploading = true
        scope.launch {
            var pass: String? = null
            if (target != null && target.encryptUploads) {
                pass = KeyVault.get(target.id)
                    ?: PassphraseGate.ask(target.name, "Nhập mã khoá để mã hoá tệp tải lên")
                        ?.also { KeyVault.put(target.id, it) }
                if (pass == null || pass.length < 8) {
                    if (pass != null) snackbar("Mã khoá phải có ít nhất 8 ký tự")
                    uploading = false
                    pendingUris = emptyList()
                    return@launch
                }
            }
            var ok = 0
            uris.forEach { uri ->
                val transfer = TransferManager.add("Đang tải lên", TransferDirection.UPLOAD, 0)
                try {
                    LibraryRepository.importOne(context, uri, folderId, target, pass) { done, total ->
                        TransferManager.progress(transfer, done)
                    }
                    TransferManager.finish(transfer)
                    ok++
                } catch (t: Throwable) {
                    TransferManager.finish(transfer, humanizeError(t))
                    snackbar("Tải lên thất bại: ${humanizeError(t)}")
                }
            }
            uploading = false
            pendingUris = emptyList()
            if (ok > 0) snackbar("Đã thêm $ok tệp vào Tệp")
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            pendingUris = uris
            destFolderId = currentFolderId
            destTarget = null
            showDestination = true
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (selectionMode) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { clearSelection() }) {
                        Icon(Icons.Filled.Close, contentDescription = "Huỷ")
                    }
                    Text(
                        text = "${selectedFolders.size + selectedItems.size} đã chọn",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        showMove = true
                    }) {
                        Icon(Icons.Filled.DriveFileMove, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Chuyển")
                    }
                    TextButton(onClick = { showDelete = true }) {
                        Text("Xoá khỏi Tệp", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        } else {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = currentFolder?.name?.takeIf { it.isNotBlank() } ?: "Tệp",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (searching) "Tìm kiếm trong Tệp" else buildString {
                                append("Tệp")
                                path.forEach { append(" / "); append(it.name) }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    if (searching) {
                        IconButton(onClick = { searchMode = false; query = "" }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Đóng tìm kiếm")
                        }
                    } else if (currentFolderId != LibraryStore.ROOT_ID) {
                        IconButton(onClick = {
                            currentFolderId = currentFolder?.parentId?.takeIf { it.isNotBlank() }
                                ?: LibraryStore.ROOT_ID
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Lên thư mục trên")
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { searchMode = true }) {
                        Icon(Icons.Filled.Search, contentDescription = "Tìm kiếm")
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Tuỳ chọn")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Thư mục mới") },
                                leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    newFolderName = ""
                                    showNewFolder = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Tải tệp lên") },
                                leadingIcon = { Icon(Icons.Filled.UploadFile, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    picker.launch(arrayOf("*/*"))
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        }

        if (searchMode) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Tìm trong Tệp") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "Xoá")
                        }
                    }
                },
            )
        }

        Box(Modifier.weight(1f)) {
            if (visibleFolders.isEmpty() && visibleItems.isEmpty()) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        Icons.Filled.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(64.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = if (searching) "Không tìm thấy kết quả" else "Thư mục trống",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!searching) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Bấm nút + để tải tệp lên và chọn nơi lưu.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(visibleFolders, key = { "f-" + it.id }) { folder ->
                        FolderRow(
                            folder = folder,
                            count = LibraryStore.children(folder.id).size + LibraryStore.itemsIn(folder.id).size,
                            selected = folder.id in selectedFolders,
                            showPath = searching,
                            onClick = {
                                if (selectionMode) {
                                    toggle(selectedFolders, folder.id)
                                } else {
                                    currentFolderId = folder.id
                                    searchMode = false
                                    query = ""
                                }
                            },
                            onLongClick = { toggle(selectedFolders, folder.id) },
                        )
                    }
                    items(visibleItems, key = { "i-" + it.id }) { item ->
                        ItemRow(
                            item = item,
                            selected = item.id in selectedItems,
                            path = if (searching) LibraryStore.path(item.folderId).joinToString(" / ") { it.name } else "",
                            onClick = {
                                if (selectionMode) toggle(selectedItems, item.id) else openItem(item)
                            },
                            onLongClick = { toggle(selectedItems, item.id) },
                        )
                    }
                    item { Spacer(Modifier.height(96.dp)) }
                }
            }
            FloatingActionButton(
                onClick = { picker.launch(arrayOf("*/*")) },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(20.dp),
            ) {
                Icon(Icons.Filled.UploadFile, contentDescription = "Tải tệp lên")
            }
        }
    }

    if (showNewFolder) {
        AlertDialog(
            onDismissRequest = { showNewFolder = false },
            title = { Text("Thư mục mới") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Tên thư mục") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = newFolderName.trim()
                        if (name.isNotEmpty()) {
                            LibraryStore.createFolder(name, currentFolderId)
                        }
                        showNewFolder = false
                    },
                ) { Text("Tạo") }
            },
            dismissButton = { TextButton(onClick = { showNewFolder = false }) { Text("Huỷ") } },
        )
    }

    if (showMove) {
        FolderPickerDialog(
            title = "Chuyển vào thư mục",
            excluded = selectedFolders.toSet(),
            onDismiss = { showMove = false },
            onPick = { dest ->
                val folderOk = selectedFolders.all { LibraryStore.moveFolder(it, dest) }
                if (!folderOk) snackbar("Không thể chuyển thư mục vào chính nó")
                LibraryStore.moveItems(selectedItems.toSet(), dest)
                clearSelection()
                showMove = false
                snackbar("Đã chuyển")
            },
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("Xoá khỏi Tệp?") },
            text = { Text("Chỉ xoá khỏi thư viện của app. Tệp trên Telegram/S3/WebDAV vẫn được giữ nguyên.") },
            confirmButton = {
                TextButton(onClick = {
                    LibraryStore.removeItems(selectedItems.toSet())
                    selectedFolders.forEach { LibraryStore.deleteFolderRecursive(it) }
                    clearSelection()
                    showDelete = false
                    snackbar("Đã xoá khỏi Tệp")
                }) { Text("Xoá", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showDelete = false }) { Text("Huỷ") } },
        )
    }

    if (showDestination) {
        AlertDialog(
            onDismissRequest = { if (!uploading) showDestination = false },
            title = { Text("Chọn nơi lưu") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${pendingUris.size} tệp sẽ được thêm vào Tệp.", style = MaterialTheme.typography.bodySmall)
                    Text("Thư mục đích", style = MaterialTheme.typography.labelMedium)
                    OutlinedButtonBlock(
                        text = folderPathLabel(destFolderId),
                        onClick = { showDestPicker = true },
                    )
                    Text("Lưu vào", style = MaterialTheme.typography.labelMedium)
                    OutlinedButtonBlock(
                        text = destTarget?.let { "${it.name} (${providerLabel(it.type)})" }
                            ?: "Thiết bị (bộ nhớ app)",
                        onClick = { showTargetPicker = true },
                    )
                    if (destTarget == null) {
                        Text(
                            "Tệp được sao chép vào bộ nhớ riêng của app, không hiện thư mục hệ thống.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { startUpload() }, enabled = !uploading) {
                    Text(if (uploading) "Đang thêm…" else "Thêm")
                }
            },
            dismissButton = {
                TextButton(onClick = { if (!uploading) showDestination = false }) { Text("Huỷ") }
            },
        )
    }

    if (showDestPicker) {
        FolderPickerDialog(
            title = "Chọn thư mục đích",
            excluded = emptySet(),
            onDismiss = { showDestPicker = false },
            onPick = { destFolderId = it; showDestPicker = false },
        )
    }

    if (showTargetPicker) {
        AlertDialog(
            onDismissRequest = { showTargetPicker = false },
            title = { Text("Chọn nơi lưu") },
            text = {
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    item {
                        TargetRow(
                            title = "Thiết bị (bộ nhớ app)",
                            subtitle = "Lưu trong vùng riêng của app",
                            onClick = { destTarget = null; showTargetPicker = false },
                        )
                    }
                    items(connections, key = { it.id }) { conn ->
                        TargetRow(
                            title = conn.name,
                            subtitle = providerLabel(conn.type) + if (conn.encryptUploads) " · có mã hoá" else "",
                            onClick = { destTarget = conn; showTargetPicker = false },
                        )
                    }
                    if (connections.isEmpty()) {
                        item {
                            Text(
                                "Chưa có máy chủ. Thêm trong tab Máy chủ.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTargetPicker = false }) { Text("Đóng") }
            },
        )
    }
}

@Composable
private fun OutlinedButtonBlock(text: String, onClick: () -> Unit) {
    androidx.compose.material3.OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderRow(
    folder: LibraryFolder,
    count: Int,
    selected: Boolean,
    showPath: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(40.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(folder.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = buildString {
                    append("$count mục")
                    if (showPath) {
                        val p = LibraryStore.path(folder.id).joinToString(" / ") { it.name }
                        if (p.isNotBlank()) { append(" · "); append(p) }
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) Text("✓", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRow(
    item: LibraryItem,
    selected: Boolean,
    path: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = when {
                isImageName(item.name) -> Icons.Filled.Image
                isVideoName(item.name) -> Icons.Filled.Movie
                isAudioName(item.name) -> Icons.Filled.AudioFile
                item.mime.startsWith("text/") -> Icons.Filled.Description
                else -> Icons.Filled.InsertDriveFile
            },
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(34.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (item.encrypted) {
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Filled.Lock, contentDescription = "Mã hoá", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SourceBadge(item.source)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = buildString {
                        append(formatBytes(item.size))
                        if (item.lastModified > 0) { append(" · "); append(formatDate(item.lastModified)) }
                        if (path.isNotBlank()) { append(" · "); append(path) }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) Text("✓", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SourceBadge(source: LibrarySource) {
    val (label, color) = when (source) {
        LibrarySource.DEVICE -> "Thiết bị" to Color(0xFF6FBF8B)
        LibrarySource.S3 -> "S3" to Color(0xFFE8A15C)
        LibrarySource.WEBDAV -> "WebDAV" to Color(0xFF9B8BE0)
        LibrarySource.TELEGRAM -> "Telegram" to Color(0xFF5CA8E8)
    }
    Surface(
        color = color.copy(alpha = 0.16f),
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FolderPickerDialog(
    title: String,
    excluded: Set<String>,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val folders by LibraryStore.folders.collectAsStateWithLifecycle()
    val flat = LibraryStore.flattenedFolders()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(flat, key = { it.first.id }) { (folder, depth) ->
                    val isExcluded = folder.id in excluded ||
                        excluded.any { LibraryStore.isDescendant(folder.id, it) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(enabled = !isExcluded, onClick = { onPick(folder.id) })
                            .padding(start = (12 + depth * 16).dp, top = 10.dp, bottom = 10.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.Folder,
                            contentDescription = null,
                            tint = if (isExcluded) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = if (folder.id == LibraryStore.ROOT_ID) "Tệp (gốc)" else folder.name,
                            color = if (isExcluded) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Đóng") } },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TargetRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun toggle(list: MutableList<String>, id: String) {
    if (id in list) list.remove(id) else list.add(id)
}

private fun folderPathLabel(folderId: String): String {
    val path = LibraryStore.path(folderId)
    return if (path.isEmpty()) "Tệp (gốc)" else "Tệp / " + path.joinToString(" / ") { it.name }
}

private fun providerLabel(type: ProviderType): String = when (type) {
    ProviderType.S3 -> "S3"
    ProviderType.WEBDAV -> "WebDAV"
    ProviderType.TELEGRAM -> "Telegram"
}
