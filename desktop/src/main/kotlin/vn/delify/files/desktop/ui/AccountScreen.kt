package vn.delify.files.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import vn.delify.files.desktop.liquidGlass
import vn.delify.files.desktop.account.AccountUiState
import vn.delify.files.desktop.account.VaultStatus
import vn.delify.files.sync.ProviderInfo
import vn.delify.files.sync.SyncApiClient
import vn.delify.files.util.formatBytes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Account, vault and sync screen. It only renders [state] and invokes callbacks, so the same
 * composable is used by the running app and by the screenshot tests.
 */
@Composable
fun AccountScreen(
    state: AccountUiState,
    onSetServerUrl: suspend (String) -> Boolean,
    onLogin: suspend (String, String) -> Unit,
    onRegister: suspend (String, String) -> Unit,
    onOAuth: suspend (String) -> Unit,
    onSetupVault: suspend (String, String) -> Unit,
    onUnlock: suspend (String) -> Unit,
    onLogout: () -> Unit,
    onSync: suspend () -> Unit,
    onChooseFolder: () -> Unit,
    onRefreshProviders: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Tài khoản", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Đăng nhập để đồng bộ kho mã hoá giữa các thiết bị.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.busy) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }

        state.error?.let { ErrorBanner(it) }

        ServerSettings(
            state = state,
            onConnect = { url ->
                scope.launch {
                    onSetServerUrl(url)
                }
            },
            onRefreshProviders = { scope.launch { onRefreshProviders() } },
        )

        if (state.user == null) {
            AuthPanel(
                state = state,
                onLogin = { email, password -> scope.launch { onLogin(email, password) } },
                onRegister = { email, password -> scope.launch { onRegister(email, password) } },
                onOAuth = { provider -> scope.launch { onOAuth(provider) } },
            )
        } else {
            IdentityCard(state = state, onLogout = onLogout)
            when {
                state.vault == VaultStatus.UNLOCKED -> SyncPanel(
                    state = state,
                    onSync = { scope.launch { onSync() } },
                    onChooseFolder = onChooseFolder,
                )
                state.needsSetup -> VaultSetupPanel(
                    busy = state.busy,
                    status = state.status,
                    onSubmit = { passphrase, confirmation ->
                        scope.launch { onSetupVault(passphrase, confirmation) }
                    },
                )
                else -> VaultUnlockPanel(
                    busy = state.busy,
                    status = state.status,
                    onSubmit = { passphrase -> scope.launch { onUnlock(passphrase) } },
                )
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    subtitle: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().liquidGlass(16.dp),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
private fun ErrorBanner(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun ServerSettings(
    state: AccountUiState,
    onConnect: (String) -> Unit,
    onRefreshProviders: () -> Unit,
) {
    var url by remember { mutableStateOf(state.baseUrl) }
    LaunchedEffect(state.baseUrl) { url = state.baseUrl }
    SectionCard(
        title = "Máy chủ đồng bộ",
        subtitle = "DeFiles Sync API. Mặc định ${SyncApiClient.DEFAULT_BASE_URL}. Chỉ đổi khi chạy máy chủ riêng.",
        trailing = {
            TextButton(onClick = onRefreshProviders, enabled = !state.busy) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Tải lại")
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("Địa chỉ máy chủ") },
                singleLine = true,
                enabled = !state.busy,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onConnect(url) }),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Button(onClick = { onConnect(url) }, enabled = !state.busy) {
                Text("Kết nối")
            }
        }
    }
}

@Composable
private fun AuthPanel(
    state: AccountUiState,
    onLogin: (String, String) -> Unit,
    onRegister: (String, String) -> Unit,
    onOAuth: (String) -> Unit,
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }

    SectionCard(
        title = "Đăng nhập",
        subtitle = "Tài khoản DeFiles tách biệt với mã khoá của kho dữ liệu.",
    ) {
        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Email") },
            singleLine = true,
            enabled = !state.busy,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Mật khẩu") },
            singleLine = true,
            enabled = !state.busy,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onLogin(email, password) }),
            supportingText = { Text("Tối thiểu 8 ký tự.") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { visible = !visible }) {
                Text(if (visible) "Ẩn mật khẩu" else "Hiện mật khẩu")
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(
                onClick = { onRegister(email, password) },
                enabled = !state.busy,
            ) {
                Text("Tạo tài khoản")
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { onLogin(email, password) },
                enabled = !state.busy,
            ) {
                Text("Đăng nhập")
            }
        }
        if (state.status != null) StatusLine(state.status, state.busy)

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            "hoặc tiếp tục với",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.providersError?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        when {
            !state.providersLoaded && state.providersError == null -> Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Đang tải nhà cung cấp đăng nhập…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.providers.isEmpty() -> Text(
                "Máy chủ chưa cấu hình nhà cung cấp đăng nhập nào (Google, Microsoft, Discord, Telegram).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> {
                state.providers.chunked(2).forEach { rowProviders ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowProviders.forEach { provider ->
                            ProviderSignInButton(
                                provider = provider,
                                enabled = !state.busy,
                                modifier = Modifier.weight(1f),
                                onClick = { onOAuth(provider.id) },
                            )
                        }
                        if (rowProviders.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderSignInButton(
    provider: ProviderInfo,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(46.dp),
    ) {
        ProviderTile(
            presetId = provider.id,
            fallbackText = provider.displayName.take(2).uppercase().ifBlank { "?" },
            colorArgb = providerColor(provider.id),
            modifier = Modifier.size(22.dp),
            corner = 6.dp,
        )
        Spacer(Modifier.width(9.dp))
        Text(
            text = "Tiếp tục với ${provider.displayName.ifBlank { provider.id }}",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
private fun IdentityCard(state: AccountUiState, onLogout: () -> Unit) {
    val user = state.user ?: return
    val initials = user.displayName
        ?.split(' ')
        ?.filter { it.isNotBlank() }
        ?.take(2)
        ?.joinToString("") { it.first().uppercase() }
        ?.takeIf { it.isNotBlank() }
        ?: user.email.take(1).uppercase()
    SectionCard(
        title = "Tài khoản đã đăng nhập",
        subtitle = "Mã khoá của kho không được máy chủ lưu giữ.",
        trailing = {
            OutlinedButton(onClick = onLogout, enabled = !state.busy) {
                Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Đăng xuất")
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    initials,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    user.displayName?.takeIf { it.isNotBlank() } ?: user.email,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    user.email,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun VaultSetupPanel(
    busy: Boolean,
    status: String?,
    onSubmit: (String, String) -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val mismatch = confirmation.isNotEmpty() && passphrase != confirmation
    SectionCard(
        title = "Tạo kho mã hoá",
        subtitle = "Mã khoá bảo vệ tên tệp và nội dung trước khi gửi lên máy chủ.",
    ) {
        Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "Mã khoá không thể khôi phục. Nếu quên, dữ liệu trên máy chủ sẽ không thể giải mã — hãy lưu mã khoá ở nơi an toàn.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
        OutlinedTextField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = { Text("Mã khoá (tối thiểu 8 ký tự)") },
            singleLine = true,
            enabled = !busy,
            isError = passphrase.isNotEmpty() && passphrase.length < 8,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = confirmation,
            onValueChange = { confirmation = it },
            label = { Text("Nhập lại mã khoá") },
            singleLine = true,
            enabled = !busy,
            isError = mismatch,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmit(passphrase, confirmation) }),
            supportingText = { if (mismatch) Text("Hai mã khoá không khớp.") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { visible = !visible }) {
                Text(if (visible) "Ẩn mã khoá" else "Hiện mã khoá")
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { onSubmit(passphrase, confirmation) },
                enabled = !busy && passphrase.length >= 8 && passphrase == confirmation,
            ) {
                Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Tạo kho")
            }
        }
        if (status != null) StatusLine(status, busy)
    }
}

@Composable
private fun VaultUnlockPanel(
    busy: Boolean,
    status: String?,
    onSubmit: (String) -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    SectionCard(
        title = "Mở khoá kho",
        subtitle = "Mã khoá chỉ giữ trong bộ nhớ của phiên này và không gửi lên máy chủ.",
    ) {
        OutlinedTextField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = { Text("Mã khoá") },
            singleLine = true,
            enabled = !busy,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmit(passphrase) }),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { visible = !visible }) {
                Text(if (visible) "Ẩn mã khoá" else "Hiện mã khoá")
            }
            Spacer(Modifier.weight(1f))
            Button(onClick = { onSubmit(passphrase) }, enabled = !busy && passphrase.isNotEmpty()) {
                Text("Mở khoá")
            }
        }
        if (status != null) StatusLine(status, busy)
    }
}

@Composable
private fun SyncPanel(
    state: AccountUiState,
    onSync: () -> Unit,
    onChooseFolder: () -> Unit,
) {
    SectionCard(
        title = "Đồng bộ kho mã hoá",
        subtitle = "Tệp được mã hoá trên máy này trước khi tải lên máy chủ.",
        trailing = {
            Icon(
                Icons.Outlined.CloudDone,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatChip("Bản sửa đổi", "#${state.revision}", Modifier.weight(1f))
            StatChip(
                "Đã dùng",
                "${formatBytes(state.usedBytes)} / ${formatBytes(state.quotaBytes)}",
                Modifier.weight(1.4f),
            )
            StatChip("Lần đồng bộ cuối", formatTimestamp(state.lastSyncAt), Modifier.weight(1.7f))
        }
        val quotaFraction = if (state.quotaBytes > 0) {
            (state.usedBytes.toFloat() / state.quotaBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        LinearProgressIndicator(
            progress = { quotaFraction },
            modifier = Modifier.fillMaxWidth().height(5.dp),
            color = MaterialTheme.colorScheme.secondary,
            trackColor = MaterialTheme.colorScheme.outlineVariant,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            Icon(
                Icons.Outlined.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(9.dp))
            Text(
                state.vaultFolder,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onChooseFolder, enabled = !state.busy) {
                Text("Đổi thư mục")
            }
        }
        if (state.syncing) {
            val fraction = state.progress
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                )
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp))
            }
        }
        if (state.status != null) StatusLine(state.status, state.syncing)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Chỉ tệp trong thư mục kho được đồng bộ. Tệp bên ngoài không bị đụng tới.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Button(onClick = onSync, enabled = !state.busy) {
                Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("Đồng bộ ngay")
            }
        }
    }
}

@Composable
private fun StatChip(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusLine(text: String, busy: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.6.dp)
        } else {
            Icon(
                Icons.Outlined.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun providerColor(id: String): Long = when (id) {
    "google" -> 0xFFFFFFFF
    "microsoft" -> 0xFFF3F3F3
    "discord" -> 0xFF5865F2
    "telegram" -> 0xFF229ED9
    else -> 0xFF334155
}

private fun formatTimestamp(timestamp: Long): String {
    if (timestamp <= 0) return "Chưa đồng bộ"
    return SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.forLanguageTag("vi-VN")).format(Date(timestamp))
}
