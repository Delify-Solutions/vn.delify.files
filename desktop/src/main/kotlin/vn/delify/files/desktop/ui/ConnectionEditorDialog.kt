package vn.delify.files.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.delify.files.data.Connection
import vn.delify.files.data.ProviderType
import vn.delify.files.data.StoragePreset
import vn.delify.files.desktop.GlassPanel
import vn.delify.files.desktop.liquidGlass
import vn.delify.files.desktop.RemoteSupport
import vn.delify.files.desktop.StoredConnection
import vn.delify.files.util.humanizeError
import java.util.UUID

@Composable
fun ConnectionEditorDialog(
    preset: StoragePreset,
    existing: Connection?,
    onDismiss: () -> Unit,
    onSave: (StoredConnection) -> String?,
) {
    val type = existing?.type ?: preset.type
    var name by remember { mutableStateOf(existing?.name ?: preset.title) }
    var endpoint by remember { mutableStateOf(existing?.endpoint ?: preset.endpoint) }
    var bucket by remember { mutableStateOf(existing?.bucket ?: "") }
    var accessKey by remember { mutableStateOf(existing?.accessKey ?: "") }
    var secretKey by remember { mutableStateOf(existing?.secretKey ?: "") }
    var sessionToken by remember { mutableStateOf(existing?.sessionToken ?: "") }
    var region by remember { mutableStateOf(existing?.region ?: preset.region) }
    var basePath by remember { mutableStateOf(existing?.basePath ?: preset.basePath) }
    var pathStyle by remember { mutableStateOf(existing?.pathStyle ?: preset.pathStyle) }
    var encryptUploads by remember { mutableStateOf(existing?.encryptUploads ?: false) }
    var showSecrets by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val logs = remember { mutableStateListOf<String>() }
    val logChannel = remember { Channel<String>(Channel.UNLIMITED) }
    val scope = rememberCoroutineScope()
    val logScroll = rememberScrollState()

    LaunchedEffect(Unit) {
        for (line in logChannel) {
            if (logs.size > 400) repeat(100) { if (logs.isNotEmpty()) logs.removeAt(0) }
            logs.add(line)
        }
    }
    LaunchedEffect(logs.size) {
        runCatching { logScroll.animateScrollTo(logScroll.maxValue) }
    }

    fun validate(): String? = when {
        name.isBlank() -> "Nhập tên hiển thị"
        endpoint.isBlank() -> "Nhập endpoint máy chủ"
        type == ProviderType.S3 && bucket.isBlank() -> "Nhập tên bucket"
        accessKey.isBlank() -> if (type == ProviderType.S3) "Nhập access key" else "Nhập tên đăng nhập"
        secretKey.isBlank() -> if (type == ProviderType.S3) "Nhập secret key" else "Nhập mật khẩu"
        else -> null
    }

    fun buildConnection(id: String): Connection = Connection(
        id = id,
        name = name.trim(),
        type = type,
        endpoint = endpoint.trim(),
        bucket = bucket.trim(),
        accessKey = accessKey.trim(),
        secretKey = secretKey,
        sessionToken = sessionToken.trim(),
        region = region.trim(),
        basePath = basePath.trim(),
        pathStyle = pathStyle,
        encryptUploads = encryptUploads,
    )

    fun runTest() {
        val problem = validate()
        if (problem != null) {
            saveError = problem
            return
        }
        saveError = null
        logs.clear()
        testing = true
        val target = buildConnection(existing?.id ?: "test-${UUID.randomUUID()}")
        scope.launch {
            logChannel.trySend("Bắt đầu kiểm tra ${preset.title}…")
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val client = RemoteSupport.client(target)
                    try {
                        client.test { line -> logChannel.trySend(line) }
                    } finally {
                        client.close()
                    }
                }
            }
            result.onFailure { error ->
                logChannel.trySend("✗ ${humanizeError(error)}")
            }
            val ok = result.getOrDefault(false)
            logChannel.trySend(if (ok) "✓ Kết nối thành công" else "✗ Kết nối thất bại")
            testing = false
        }
    }

    Dialog(
        onDismissRequest = { if (!testing) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        GlassPanel(
            modifier = Modifier.width(700.dp).heightIn(max = 720.dp),
            corner = 16.dp,
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProviderTile(
                        presetId = preset.id,
                        fallbackText = preset.title.take(2).uppercase(),
                        colorArgb = preset.colorArgb,
                        modifier = Modifier.size(44.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (existing == null) "Thêm ${preset.title}" else "Chỉnh sửa ${preset.title}",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TypeBadge(type)
                            if (preset.hint.isNotBlank()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    preset.hint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    IconButton(onClick = onDismiss, enabled = !testing) {
                        Icon(Icons.Outlined.Close, contentDescription = "Đóng")
                    }
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(12.dp))

                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Tên hiển thị") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        label = { Text("Endpoint") },
                        placeholder = { Text("https://…") },
                        singleLine = true,
                        supportingText = { Text("Địa chỉ máy chủ S3 hoặc URL WebDAV đầy đủ") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (type == ProviderType.S3) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = bucket,
                                onValueChange = { bucket = it },
                                label = { Text("Bucket") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = region,
                                onValueChange = { region = it },
                                label = { Text("Region") },
                                singleLine = true,
                                supportingText = { Text("Ví dụ us-east-1") },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = accessKey,
                            onValueChange = { accessKey = it },
                            label = { Text(if (type == ProviderType.S3) "Access key" else "Tên đăng nhập") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = secretKey,
                            onValueChange = { secretKey = it },
                            label = { Text(if (type == ProviderType.S3) "Secret key" else "Mật khẩu") },
                            singleLine = true,
                            visualTransformation = if (showSecrets) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showSecrets = !showSecrets }) {
                                    Icon(
                                        if (showSecrets) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = if (showSecrets) "Ẩn bí mật" else "Hiện bí mật",
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (type == ProviderType.S3) {
                        OutlinedTextField(
                            value = sessionToken,
                            onValueChange = { sessionToken = it },
                            label = { Text("Session token (tuỳ chọn)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    OutlinedTextField(
                        value = basePath,
                        onValueChange = { basePath = it },
                        label = { Text("Thư mục gốc (base path, tuỳ chọn)") },
                        placeholder = { Text("ví dụ: backups/2026") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (type == ProviderType.S3) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Path-style URL", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Bật cho MinIO và phần lớn máy chủ S3 tự triển khai.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = pathStyle, onCheckedChange = { pathStyle = it })
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Mã hoá tệp tải lên (AES-GCM)", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Tệp được mã hoá theo từng khối trước khi tải lên; cần mã khoá để mở.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = encryptUploads, onCheckedChange = { encryptUploads = it })
                }

                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { runTest() }, enabled = !testing) {
                        if (testing) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(if (testing) "Đang kiểm tra…" else "Kiểm tra kết nối")
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Đọc danh sách, ghi thử và xoá thử.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (logs.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp, max = 130.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(logScroll)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            logs.forEach { line ->
                                Text(
                                    line,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = when {
                                        line.startsWith("✓") -> MaterialTheme.colorScheme.primary
                                        line.startsWith("✗") -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                    }
                }

                if (saveError != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        saveError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Thông tin đăng nhập chỉ lưu cục bộ trên máy này.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismiss, enabled = !testing) { Text("Huỷ") }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = {
                            val problem = validate()
                            if (problem != null) {
                                saveError = problem
                                return@Button
                            }
                            saveError = null
                            val id = existing?.id ?: UUID.randomUUID().toString()
                            val problemMessage = onSave(StoredConnection(buildConnection(id), preset.id))
                            if (problemMessage != null) saveError = problemMessage
                        },
                        enabled = !testing,
                    ) {
                        Text(if (existing == null) "Thêm kho lưu trữ" else "Lưu thay đổi")
                    }
                }
            }
        }
    }
}
