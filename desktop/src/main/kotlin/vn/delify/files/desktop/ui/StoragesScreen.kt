package vn.delify.files.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import vn.delify.files.data.Connection
import vn.delify.files.data.ProviderType
import vn.delify.files.data.StoragePreset
import vn.delify.files.data.StoragePresets
import vn.delify.files.desktop.GlassPanel
import vn.delify.files.desktop.liquidGlass
import vn.delify.files.desktop.ConnectionsJson
import vn.delify.files.desktop.ConnectionsRepository
import vn.delify.files.desktop.RemoteSupport
import vn.delify.files.desktop.StoredConnection
import vn.delify.files.desktop.TransferCenter

@Composable
fun StoragesScreen(
    connections: List<StoredConnection>,
    repository: ConnectionsRepository,
    onOpenRemote: (String) -> Unit,
) {
    var pickerOpen by remember { mutableStateOf(false) }
    var telegramLogin by remember { mutableStateOf(false) }
    var editorTarget by remember { mutableStateOf<Pair<StoragePreset, Connection?>?>(null) }
    var deleting by remember { mutableStateOf<StoredConnection?>(null) }

    Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Kho lưu trữ", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Kết nối S3 hoặc WebDAV. Thông tin đăng nhập chỉ lưu trên máy này.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(onClick = { pickerOpen = true }) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Thêm kho lưu trữ")
            }
        }
        Spacer(Modifier.height(16.dp))

        if (connections.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Surface(
                    color = Color.Transparent,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.widthIn(max = 520.dp).liquidGlass(18.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(30.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Icon(
                                Icons.Outlined.Cloud,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(14.dp).size(30.dp),
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text("Chưa có kho lưu trữ", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Thêm Amazon S3, Cloudflare R2, MinIO, Nextcloud hoặc bất kỳ máy chủ WebDAV nào. Dùng nút “Kiểm tra kết nối” để xác thực trước khi lưu.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { pickerOpen = true }) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Thêm kho lưu trữ")
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 20.dp),
            ) {
                item {
                    TelegramStorageCard(
                        connected = connections.any { it.connection.type == ProviderType.TELEGRAM },
                        onConnect = { telegramLogin = true },
                    )
                }
                items(connections, key = { it.connection.id }) { stored ->
                    StorageCard(
                        stored = stored,
                        onOpen = { onOpenRemote(stored.connection.id) },
                        onEdit = {
                            val preset = StoragePresets.byId(stored.presetId)
                                ?: StoragePresets.byId(ConnectionsJson.inferPresetId(stored.connection))
                                ?: StoragePresets.byId("s3_custom")
                            if (preset != null) editorTarget = preset to stored.connection
                        },
                        onDelete = { deleting = stored },
                    )
                }
            }
        }
    }

    if (telegramLogin) {
        TelegramLoginDialog(
            onLoggedIn = { name ->
                telegramLogin = false
                val existing = connections.firstOrNull { it.connection.type == ProviderType.TELEGRAM }
                val connection = existing?.connection ?: Connection(
                    id = "telegram-saved",
                    name = "Telegram Saved Messages",
                    type = ProviderType.TELEGRAM,
                )
                val error = repository.save(StoredConnection(connection = connection, presetId = "telegram"))
                if (error == null) {
                    TransferCenter.notify("Telegram đã kết nối${if (name.isNotBlank()) ": $name" else ""}")
                } else {
                    TransferCenter.notifyError("Không lưu được kho Telegram: $error")
                }
            },
            onDismiss = { telegramLogin = false },
        )
    }

    if (pickerOpen) {
        ProviderPickerDialog(
            onDismiss = { pickerOpen = false },
            onPick = { preset ->
                pickerOpen = false
                editorTarget = preset to null
            },
        )
    }

    editorTarget?.let { (preset, existing) ->
        ConnectionEditorDialog(
            preset = preset,
            existing = existing,
            onDismiss = { editorTarget = null },
            onSave = { stored ->
                val error = repository.save(stored)
                if (error == null) {
                    editorTarget = null
                    TransferCenter.notify(
                        if (existing == null) {
                            "Đã thêm kho lưu trữ ${stored.connection.name}"
                        } else {
                            "Đã lưu ${stored.connection.name}"
                        },
                    )
                }
                error
            },
        )
    }

    deleting?.let { stored ->
        ConfirmDialog(
            title = "Xoá kho lưu trữ",
            text = "Xoá \"${stored.connection.name}\" khỏi danh sách? Tệp trên máy chủ không bị xoá, nhưng thông tin đăng nhập lưu trên máy này sẽ bị xoá.",
            onConfirm = {
                val error = repository.delete(stored.connection.id)
                deleting = null
                if (error == null) {
                    TransferCenter.notify("Đã xoá ${stored.connection.name}")
                } else {
                    TransferCenter.notifyError("Không xoá được kho lưu trữ: $error")
                }
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun StorageCard(
    stored: StoredConnection,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val connection = stored.connection
    val supported = RemoteSupport.isSupported(connection.type)
    val preset = StoragePresets.byId(stored.presetId)
    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().liquidGlass(14.dp),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProviderTile(
                presetId = stored.presetId,
                fallbackText = connection.name.take(2).uppercase(),
                colorArgb = presetColor(stored.presetId),
                modifier = Modifier.size(46.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        connection.name,
                        style = MaterialTheme.typography.titleMedium,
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
                Spacer(Modifier.height(3.dp))
                Text(
                    storageDetail(connection),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            Button(onClick = onOpen, enabled = supported) {
                Text(if (supported) "Mở" else "Không hỗ trợ")
            }
            if (supported) {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Outlined.Edit, contentDescription = "Chỉnh sửa ${connection.name}")
                }
            }
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = "Xoá ${connection.name}",
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun TelegramStorageCard(
    connected: Boolean,
    onConnect: () -> Unit,
) {
    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().liquidGlass(14.dp),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProviderTile(
                presetId = "telegram",
                fallbackText = "TG",
                colorArgb = presetColor("telegram"),
                modifier = Modifier.size(46.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Telegram Saved Messages", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(8.dp))
                    TypeBadge(ProviderType.TELEGRAM)
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    "Tệp nằm trong Saved Messages của tài khoản Telegram; đăng nhập bằng SĐT và mã xác thực.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Button(onClick = onConnect) {
                Text(if (connected) "Đăng nhập lại" else "Đăng nhập")
            }
        }
    }
}

private fun storageDetail(connection: Connection): String = when (connection.type) {
    ProviderType.S3 -> buildString {
        if (connection.bucket.isNotBlank()) append(connection.bucket)
        if (connection.endpoint.isNotBlank()) {
            if (isNotEmpty()) append(" · ")
            append(connection.endpoint)
        }
        if (isEmpty()) append("Chưa cấu hình endpoint")
    }
    ProviderType.WEBDAV -> connection.endpoint.ifBlank { "Chưa cấu hình endpoint" }
    ProviderType.TELEGRAM -> "Telegram Saved Messages"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderPickerDialog(
    onDismiss: () -> Unit,
    onPick: (StoragePreset) -> Unit,
) {
    val visible = remember {
        StoragePresets.all.filter { it.type != ProviderType.TELEGRAM }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        GlassPanel(
            modifier = Modifier.width(780.dp).heightIn(max = 680.dp),
            corner = 18.dp,
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Chọn nhà cung cấp", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Cấu hình S3 hoặc WebDAV — có thể chỉnh sửa sau khi thêm.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, contentDescription = "Đóng")
                    }
                }
                Spacer(Modifier.height(14.dp))
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    StoragePresets.categories.forEach { category ->
                        val presets = visible.filter { it.category == category }
                        if (presets.isEmpty()) return@forEach
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                category,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.SemiBold,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                presets.forEach { preset ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .width(226.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { onPick(preset) },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            ProviderTile(
                                                presetId = preset.id,
                                                fallbackText = preset.iconText,
                                                colorArgb = preset.colorArgb,
                                                modifier = Modifier.size(36.dp),
                                                corner = 9.dp,
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    preset.title,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    if (preset.type == ProviderType.S3) "S3" else "WebDAV",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Text(
                        "Telegram dùng chung tài khoản với app Android nhưng là phiên TDLib riêng trên máy này.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
