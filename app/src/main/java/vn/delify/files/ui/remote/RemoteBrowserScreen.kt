package vn.delify.files.ui.remote

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vn.delify.files.R
import vn.delify.files.crypto.EncFile
import vn.delify.files.crypto.KeyVault
import vn.delify.files.data.Connection
import vn.delify.files.data.ConnectionStore
import vn.delify.files.data.LibraryRepository
import vn.delify.files.data.ProviderType
import vn.delify.files.data.RemoteEntry
import vn.delify.files.data.TransferDirection
import vn.delify.files.data.TransferManager
import vn.delify.files.data.remote.RemoteClient
import vn.delify.files.data.remote.RemoteFactory
import vn.delify.files.ui.PassphraseGate
import vn.delify.files.ui.library.FolderPickerDialog
import vn.delify.files.util.formatBytes
import vn.delify.files.util.formatDate
import vn.delify.files.util.humanizeError
import vn.delify.files.util.isAudioName
import vn.delify.files.util.isImageName
import vn.delify.files.util.isVideoName
import vn.delify.files.util.joinPrefix
import vn.delify.files.util.nameFromKey
import vn.delify.files.util.parentPrefix
import vn.delify.files.util.safeName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteBrowserScreen(
    connectionId: String,
    initialPrefix: String,
    onBack: () -> Unit,
    onPreview: (key: String, isVideo: Boolean) -> Unit,
    snackbar: (String) -> Unit,
) {
    val connection = remember(connectionId) { ConnectionStore.get(connectionId) }
    if (connection == null) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "Không tìm thấy kết nối",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onBack) { Text("Quay lại") }
            }
        }
        return
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var client by remember(connectionId) { mutableStateOf<RemoteClient?>(null) }
    var clientInitTick by remember { mutableStateOf(0) }

    DisposableEffect(connectionId, client) {
        onDispose { client?.close() }
    }

    var prefix by remember(connectionId) { mutableStateOf(initialPrefix) }
    var loading by remember(connectionId) { mutableStateOf(true) }
    var entries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var error by remember(connectionId) { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    var menuOpen by remember { mutableStateOf(false) }
    var showNewFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<RemoteEntry?>(null) }
    var infoTarget by remember { mutableStateOf<RemoteEntry?>(null) }
    var libraryTarget by remember { mutableStateOf<RemoteEntry?>(null) }

    suspend fun passphraseForConnection(hint: String = "Nhập mã khoá để giải mã"): String? {
        KeyVault.get(connection.id)?.takeIf { it.length >= 8 }?.let { return it }
        val entered = PassphraseGate.ask(connection.name, hint) ?: return null
        val pass = entered.trim()
        if (pass.length < 8) {
            snackbar("Mã khoá phải có ít nhất 8 ký tự")
            return null
        }
        KeyVault.put(connection.id, pass)
        return pass
    }

    fun startNewFolder() {
        val target = prefix
        val folder = safeName(newFolderName)
        showNewFolder = false
        newFolderName = ""
        if (folder.isBlank()) return
        scope.launch {
            val active = client ?: return@launch
            val failure = withContext(Dispatchers.IO) {
                runCatching { active.mkdir(joinPrefix(target, folder) + "/") }
                    .exceptionOrNull()
                    ?.let { humanizeError(it) }
            }
            if (failure == null) {
                refreshTick++
                snackbar("Đã tạo thư mục")
            } else {
                snackbar(context.getString(R.string.operation_failed, failure))
            }
        }
    }

    fun startDelete(entry: RemoteEntry) {
        scope.launch {
            val active = client ?: return@launch
            val failure = withContext(Dispatchers.IO) {
                runCatching { active.delete(entry.key) }
                    .exceptionOrNull()
                    ?.let { humanizeError(it) }
            }
            if (failure == null) {
                refreshTick++
                snackbar(context.getString(R.string.delete_done))
            } else {
                snackbar(context.getString(R.string.operation_failed, failure))
            }
        }
    }

    fun startDownload(entry: RemoteEntry) {
        scope.launch {
            val active = client ?: return@launch
            val encrypted = EncFile.isEncrypted(entry.key)
            val pass = if (encrypted) passphraseForConnection() else null
            if (encrypted && pass == null) return@launch

            val plainName = safeName(EncFile.displayName(entry.key).ifBlank { nameFromKey(entry.key) })
            var destFile: File? = null
            val failure = withContext(Dispatchers.IO) {
                try {
                    val destDir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        context.getString(R.string.download_subdir),
                    )
                    if (!destDir.exists() && !destDir.mkdirs()) {
                        throw IOException("Không tạo được thư mục tải xuống")
                    }
                    val dest = uniqueFile(destDir, plainName)
                    destFile = dest
                    var transferId = -1L
                    try {
                        val total = if (encrypted) {
                            EncFile.plainSizeOf(active, entry.key)
                        } else {
                            active.head(entry.key)
                        }
                        transferId = TransferManager.add(dest.name, TransferDirection.DOWNLOAD, total)
                        if (encrypted) {
                            EncFile.decryptToFile(active, entry.key, pass!!, dest) { done ->
                                TransferManager.progress(transferId, done)
                            }
                        } else {
                            dest.outputStream().use { out ->
                                var offset = 0L
                                while (offset < total) {
                                    val end = minOf(offset + CHUNK_SIZE, total) - 1
                                    val block = active.getRange(entry.key, offset, end)
                                    if (block.isEmpty()) break
                                    out.write(block)
                                    offset += block.size
                                    TransferManager.progress(transferId, offset)
                                }
                            }
                        }
                        TransferManager.finish(transferId)
                        null
                    } catch (t: Throwable) {
                        if (transferId > 0) TransferManager.finish(transferId, humanizeError(t))
                        if (encrypted && t.message?.contains("Sai mã khoá") == true) {
                            KeyVault.clear(connection.id)
                        }
                        dest.delete()
                        humanizeError(t)
                    }
                } catch (t: Throwable) {
                    humanizeError(t)
                }
            }
            if (failure == null) {
                snackbar(
                    context.getString(
                        R.string.download_done,
                        destFile?.name ?: plainName,
                    ),
                )
            } else {
                snackbar(context.getString(R.string.operation_failed, failure))
            }
        }
    }

    fun startUpload(uri: Uri) {
        scope.launch {
            val active = client ?: return@launch
            val targetPrefix = prefix
            val resolvedName = withContext(Dispatchers.IO) { displayNameOf(context, uri) }
            val name = safeName(resolvedName ?: "").ifBlank { "tep_${System.currentTimeMillis()}" }
            val pass = if (connection.encryptUploads) {
                passphraseForConnection("Nhập mã khoá để mã hoá tệp tải lên")
            } else null
            if (connection.encryptUploads && pass == null) {
                Log.w("DelifyFiles", "upload aborted: no passphrase")
                return@launch
            }
            Log.d("DelifyFiles", "upload uri=$uri name=$name passLen=${pass?.length}")

            val failure = withContext(Dispatchers.IO) {
                var local: File? = null
                var transferId = -1L
                try {
                    val localFile = File(context.cacheDir, "upload_${UUID.randomUUID()}_$name")
                    local = localFile
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IOException("Không mở được tệp đã chọn")
                    input.use { source ->
                        localFile.outputStream().use { target -> source.copyTo(target) }
                    }
                    Log.d("DelifyFiles", "copied local file size=${localFile.length()}")
                    var key = joinPrefix(targetPrefix, name)
                    transferId = TransferManager.add(name, TransferDirection.UPLOAD, localFile.length())
                    if (pass != null) {
                        key = EncFile.encryptedKey(key)
                        val temp = File(context.cacheDir, "enc_${UUID.randomUUID()}.tmp")
                        try {
                            val encrypted = EncFile.encryptFile(localFile, pass, temp) { done ->
                                TransferManager.progress(transferId, done)
                            }
                            Log.d("DelifyFiles", "encrypted size=${encrypted.encryptedSize} key=$key")
                            active.put(encrypted.file, key, encrypted.sha256Hex) { done ->
                                TransferManager.progress(transferId, done)
                            }
                            Log.d("DelifyFiles", "put finished key=$key")
                        } finally {
                            temp.delete()
                        }
                    } else {
                        active.put(localFile, key, null) { done ->
                            TransferManager.progress(transferId, done)
                        }
                    }
                    TransferManager.finish(transferId)
                    null
                } catch (t: Throwable) {
                    Log.e("DelifyFiles", "upload failed", t)
                    if (transferId > 0) TransferManager.finish(transferId, humanizeError(t))
                    humanizeError(t)
                } finally {
                    local?.delete()
                }
            }

            if (failure == null) {
                refreshTick++
                snackbar("Đã tải lên: $name")
            } else {
                snackbar(context.getString(R.string.operation_failed, failure))
            }
        }
    }

    fun onEntryClick(entry: RemoteEntry) {
        if (entry.isDir) {
            prefix = if (entry.key.endsWith("/")) entry.key else entry.key + "/"
            return
        }
        val plainName = EncFile.displayName(entry.key)
        val isVideo = isVideoName(plainName)
        val isPreviewable = isImageName(plainName) || isVideo
        if (!isPreviewable) {
            startDownload(entry)
            return
        }
        scope.launch {
            val active = client ?: return@launch
            if (EncFile.isEncrypted(entry.key)) {
                val pass = passphraseForConnection() ?: return@launch
                val check = withContext(Dispatchers.IO) {
                    runCatching { EncFile.checkPassphrase(active, entry.key, pass) }
                }
                val failure = check.exceptionOrNull()
                if (failure != null) {
                    snackbar(humanizeError(failure))
                    return@launch
                }
                if (check.getOrDefault(false).not()) {
                    KeyVault.clear(connection.id)
                    snackbar("Sai mã khoá")
                    return@launch
                }
            }
            onPreview(entry.key, isVideo)
        }
    }

    val uploadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) startUpload(uri)
    }
    val pickUpload: () -> Unit = { uploadLauncher.launch(arrayOf("*/*")) }

    LaunchedEffect(connectionId, clientInitTick) {
        loading = true
        error = null
        val result = withContext(Dispatchers.IO) { runCatching { RemoteFactory.create(connection) } }
        result.onSuccess { created -> client = created }
            .onFailure {
                error = humanizeError(it)
                loading = false
            }
    }

    LaunchedEffect(client, prefix, refreshTick) {
        val active = client ?: return@LaunchedEffect
        loading = true
        error = null
        val result = withContext(Dispatchers.IO) { runCatching { active.list(prefix) } }
        result.onSuccess { listing ->
            entries = listing.entries.sortedWith(
                compareBy<RemoteEntry> { !it.isDir }
                    .thenBy { entryDisplayName(it).lowercase() },
            )
        }.onFailure {
            error = humanizeError(it)
        }
        loading = false
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = connection.name,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = prefix.ifEmpty { "/" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (prefix.isEmpty()) onBack() else prefix = parentPrefix(prefix)
                        },
                    ) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = null)
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_upload)) },
                                leadingIcon = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    pickUpload()
                                },
                            )
                            if (connection.type != ProviderType.TELEGRAM) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.remote_new_folder)) },
                                    leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        newFolderName = ""
                                        showNewFolder = true
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.menu_refresh)) },
                                leadingIcon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    refreshTick++
                                },
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        },
        floatingActionButton = {
            if (client != null) {
                ExtendedFloatingActionButton(
                    onClick = pickUpload,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    icon = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                    text = { Text(stringResource(R.string.action_upload)) },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val currentError = error
            val currentLoading = loading
            when {
                currentError != null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudOff,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = currentError,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        TextButton(
                            onClick = {
                                if (client == null) clientInitTick++ else refreshTick++
                            },
                        ) { Text("Thử lại") }
                    }
                }
                currentLoading -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.loading),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                entries.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudOff,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.remote_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            top = 8.dp,
                            bottom = 104.dp,
                        ),
                    ) {
                        items(entries, key = { it.key }) { entry ->
                            RemoteEntryRow(
                                entry = entry,
                                onClick = { onEntryClick(entry) },
                                onDownload = { startDownload(entry) },
                                onDelete = { deleteTarget = entry },
                                onInfo = { infoTarget = entry },
                                onAddToLibrary = { libraryTarget = entry },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showNewFolder) {
        AlertDialog(
            onDismissRequest = { showNewFolder = false },
            title = { Text(stringResource(R.string.remote_new_folder)) },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text(stringResource(R.string.new_folder_title)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { startNewFolder() },
                    enabled = newFolderName.isNotBlank(),
                ) {
                    Text("Tạo")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolder = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    val target = deleteTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.confirm_delete_title, 1)) },
            text = { Text(stringResource(R.string.confirm_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    startDelete(target)
                }) {
                    Text(
                        text = stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    val info = infoTarget
    if (info != null) {
        AlertDialog(
            onDismissRequest = { infoTarget = null },
            title = { Text(stringResource(R.string.menu_info)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoRow("Tên", entryDisplayName(info))
                    InfoRow("Khoá", info.key)
                    InfoRow("Kích thước", if (info.isDir) "-" else formatBytes(info.size))
                    InfoRow("Sửa đổi", formatDate(info.lastModified))
                    InfoRow("Mã hoá", if (!info.isDir && EncFile.isEncrypted(info.key)) "Có" else "Không")
                }
            },
            confirmButton = {
                TextButton(onClick = { infoTarget = null }) {
                    Text(stringResource(R.string.action_close))
                }
            },
        )
    }

    libraryTarget?.let { entry ->
        FolderPickerDialog(
            title = "Lưu vào Tệp",
            excluded = emptySet(),
            onDismiss = { libraryTarget = null },
            onPick = { folderId ->
                LibraryRepository.addRemoteReference(connection, entry, folderId)
                libraryTarget = null
                snackbar("Đã lưu vào Tệp")
            },
        )
    }
}

@Composable
private fun RemoteEntryRow(
    entry: RemoteEntry,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onInfo: () -> Unit,
    onAddToLibrary: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val encrypted = !entry.isDir && EncFile.isEncrypted(entry.key)
    val displayName = entryDisplayName(entry)
    val icon = when {
        entry.isDir -> Icons.Outlined.Folder
        isImageName(displayName) -> Icons.Outlined.Image
        isVideoName(displayName) -> Icons.Outlined.VideoFile
        isAudioName(displayName) -> Icons.Outlined.AudioFile
        else -> Icons.Outlined.InsertDriveFile
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(26.dp),
            tint = if (entry.isDir) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (encrypted) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (entry.isDir) {
                    "Thư mục"
                } else {
                    "${formatBytes(entry.size)} · ${formatDate(entry.lastModified)}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(
                    imageVector = Icons.Outlined.MoreVert,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_download)) },
                    leadingIcon = { Icon(Icons.Outlined.Download, contentDescription = null) },
                    enabled = !entry.isDir,
                    onClick = {
                        menuOpen = false
                        onDownload()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Lưu vào Tệp") },
                    leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                    enabled = !entry.isDir,
                    onClick = {
                        menuOpen = false
                        onAddToLibrary()
                    },
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.action_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.menu_info)) },
                    leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onInfo()
                    },
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(88.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private const val CHUNK_SIZE = 1024L * 1024L

private fun entryDisplayName(entry: RemoteEntry): String =
    if (entry.isDir) {
        entry.name.ifBlank { entry.key.trimEnd('/').substringAfterLast('/') }
    } else {
        EncFile.displayName(entry.key)
    }

private fun uniqueFile(dir: File, name: String): File {
    var candidate = File(dir, name)
    if (!candidate.exists()) return candidate
    val base = name.substringBeforeLast('.', name)
    val extension = name.substringAfterLast('.', "")
    var index = 1
    while (candidate.exists()) {
        val suffix = if (extension.isEmpty()) "$base ($index)" else "$base ($index).$extension"
        candidate = File(dir, suffix)
        index++
    }
    return candidate
}

private fun displayNameOf(context: Context, uri: Uri): String? {
    var result: String? = null
    runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) result = cursor.getString(index)
            }
        }
    }
    return result?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
}
