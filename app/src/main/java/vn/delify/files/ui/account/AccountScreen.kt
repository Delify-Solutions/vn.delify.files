package vn.delify.files.ui.account

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import vn.delify.files.R
import vn.delify.files.data.account.AccountController
import vn.delify.files.data.account.AccountState
import vn.delify.files.sync.AccountPlan
import vn.delify.files.sync.PlanOffer
import vn.delify.files.sync.ProviderInfo
import vn.delify.files.util.formatBytes
import vn.delify.files.util.formatDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val state by AccountController.state.collectAsStateWithLifecycle()
    val providers by AccountController.providers.collectAsStateWithLifecycle()
    val providerStatus by AccountController.providerStatus.collectAsStateWithLifecycle()
    val plan by AccountController.plan.collectAsStateWithLifecycle()
    val busy by AccountController.busy.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Tài khoản & đồng bộ") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (val current = state) {
                is AccountState.SignedOut -> SignedOutPanel(providers, providerStatus, busy)
                is AccountState.NeedsVault -> VaultSetupPanel(current, busy, plan)
                is AccountState.NeedsUnlock -> VaultUnlockPanel(current, busy, plan)
                is AccountState.Unlocked -> UnlockedPanel(current, plan)
                is AccountState.Syncing -> SyncingPanel(current)
                is AccountState.Error -> ErrorPanel(current)
            }
        }
    }
}

@Composable
private fun SignedOutPanel(
    providers: List<ProviderInfo>,
    providerStatus: AccountController.ProviderStatus,
    busy: Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var serverUrl by rememberSaveable { mutableStateOf(AccountController.serverUrl) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    AccountCard {
        SectionTitle(Icons.Filled.CloudSync, "Máy chủ đồng bộ")
        OutlinedTextField(
            value = serverUrl,
            onValueChange = { serverUrl = it },
            label = { Text("Địa chỉ máy chủ") },
            placeholder = { Text("http://10.0.2.2:8787") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Mặc định cho emulator: http://10.0.2.2:8787",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = {
                if (AccountController.setBaseUrl(serverUrl)) {
                    serverUrl = AccountController.serverUrl
                    localError = null
                } else {
                    localError = "Địa chỉ máy chủ không hợp lệ."
                }
            },
            enabled = !busy,
        ) {
            Text("Lưu địa chỉ")
        }
    }

    AccountCard {
        SectionTitle(Icons.Filled.Person, "Đăng nhập")
        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Email") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Mật khẩu tài khoản") },
            singleLine = true,
            visualTransformation = if (passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                    Icon(
                        if (passwordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = null,
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (localError != null) {
            Text(
                localError.orEmpty(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    localError = validate(email, password)
                    if (localError == null) scope.launch { AccountController.login(email, password) }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) { Text("Đăng nhập") }
            OutlinedButton(
                onClick = {
                    localError = validate(email, password)
                    if (localError == null) scope.launch { AccountController.register(email, password) }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) { Text("Tạo tài khoản") }
        }
        if (busy) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("Đang xác thực…", style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(
            "Tài khoản chỉ dùng để đồng bộ. Mật khẩu kho mã hoá được thiết lập ở bước tiếp theo và không gửi lên máy chủ.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    AccountCard {
        SectionTitle(Icons.Filled.Lock, "Đăng nhập bằng nhà cung cấp")
        when {
            // Still asking: do not flash "nothing configured" while the request is open.
            providerStatus.loading && providers.isEmpty() -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Đang kiểm tra máy chủ…", style = MaterialTheme.typography.bodySmall)
                }
            }
            // Server unreachable: email/password is the only thing that can work, and the
            // user should know why the buttons are missing rather than guess.
            providerStatus.reachable == false -> {
                Text(
                    "Không kết nối được máy chủ để kiểm tra phương thức đăng nhập" +
                        (providerStatus.error?.let { ": $it" } ?: "."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    "Email và mật khẩu vẫn dùng được nếu máy chủ trực tuyến trở lại.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { AccountController.refreshProviders() }) { Text("Thử lại") }
            }
            providers.isEmpty() -> {
                Text(
                    "Máy chủ chưa cấu hình phương thức đăng nhập nào ngoài email/mật khẩu.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { AccountController.refreshProviders() }) { Text("Tải lại danh sách") }
            }
            else -> {
                providers.forEach { provider ->
                    OutlinedButton(
                        onClick = { AccountController.startOAuth(context, provider) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ProviderIcon(provider.id)
                        Spacer(Modifier.width(10.dp))
                        Text(provider.displayName.ifBlank { provider.id })
                    }
                }
                Text(
                    "Danh sách này do máy chủ trả về, nên chỉ hiện phương thức đang bật.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun VaultSetupPanel(state: AccountState.NeedsVault, busy: Boolean, plan: AccountPlan?) {
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }

    AccountHeader(state.user.email, state.user.displayName)
    plan?.let { PlanCard(it) }

    WarningCard(
        "Mật khẩu kho mã hoá toàn bộ dữ liệu đồng bộ. Nếu bạn quên mật khẩu này, " +
            "dữ liệu đã đồng bộ sẽ mất vĩnh viễn: Delify không lưu mật khẩu và không có " +
            "chức năng đặt lại.",
    )

    AccountCard {
        SectionTitle(Icons.Filled.Lock, "Tạo kho mã hoá")
        PasswordField("Mật khẩu kho (tối thiểu 8 ký tự)", passphrase, { passphrase = it }, visible, { visible = it })
        PasswordField("Nhập lại mật khẩu kho", confirmation, { confirmation = it }, visible, { visible = it })
        Text(
            "Mật khẩu kho chỉ nằm trên thiết bị này. Máy chủ chỉ nhận dữ liệu đã mã hoá.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val valid = passphrase.length >= 8 && passphrase == confirmation
        Button(
            onClick = { scope.launch { AccountController.setupVault(passphrase, confirmation) } },
            enabled = valid && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Tạo kho mã hoá") }
        if (passphrase.isNotEmpty() && passphrase.length < 8) {
            Text(
                "Cần ít nhất 8 ký tự.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (confirmation.isNotEmpty() && passphrase != confirmation) {
            Text(
                "Mật khẩu nhập lại không khớp.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
    TextButton(onClick = { AccountController.logout() }) { Text("Đăng xuất") }
}

@Composable
private fun VaultUnlockPanel(state: AccountState.NeedsUnlock, busy: Boolean, plan: AccountPlan?) {
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }

    AccountHeader(state.user.email, state.user.displayName)
    plan?.let { PlanCard(it) }
    if (state.message != null) {
        Text(state.message, color = MaterialTheme.colorScheme.error)
    }

    AccountCard {
        SectionTitle(Icons.Filled.Lock, "Mở khoá kho mã hoá")
        Text(
            "Nhập mật khẩu kho để giải mã dữ liệu đồng bộ trên thiết bị này.",
            style = MaterialTheme.typography.bodyMedium,
        )
        PasswordField("Mật khẩu kho", passphrase, { passphrase = it }, visible, { visible = it })
        Button(
            onClick = { scope.launch { AccountController.unlock(passphrase) } },
            enabled = passphrase.isNotEmpty() && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text("Mở khoá")
        }
        Text(
            "Không có chức năng đặt lại mật khẩu kho. Nếu quên, dữ liệu đồng bộ không thể khôi phục.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    TextButton(onClick = { AccountController.logout() }) { Text("Đăng xuất") }
}

/** Premium status plus what the plan unlocks, so gating is never a surprise. */
@Composable
private fun PlanCard(plan: AccountPlan) {
    AccountCard {
        SectionTitle(Icons.Filled.Star, if (plan.isPremium) "Gói Premium" else "Gói miễn phí")
        val expiresAt = plan.expiresAt
        if (plan.isPremium && expiresAt != null) {
            InfoRow("Hết hạn", formatDate(expiresAt))
        }
        InfoRow("Thiết bị tối đa", plan.capabilities.maxDevices.toString())
        InfoRow(
            "Đồng bộ điện thoại ↔ máy tính ↔ web",
            if (plan.capabilities.crossDeviceSync) "Có" else "Cần Premium",
        )
        InfoRow("Truy cập web", if (plan.capabilities.webAccess) "Có" else "Cần Premium")
        if (!plan.isPremium) {
            Text(
                "Premium mở khoá đồng bộ giữa điện thoại, máy tính và web. Mã khoá dữ liệu vẫn chỉ bạn giữ.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            plan.upgrade?.let { offer -> UpgradeOffer(offer) }
        }
    }
}

@Composable
private fun UpgradeOffer(offer: PlanOffer) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            "${offer.title} · ${formatVnd(offer.priceVnd)} / ${offer.periodDays} ngày",
            style = MaterialTheme.typography.bodyMedium,
        )
        offer.benefits.forEach { benefit ->
            Text("• $benefit", style = MaterialTheme.typography.bodySmall)
        }
        Text(
            "Mở web hoặc liên hệ hỗ trợ để nhận mã kích hoạt, rồi nhập mã trong ứng dụng.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun UnlockedPanel(state: AccountState.Unlocked, plan: AccountPlan?) {
    AccountHeader(state.user.email, state.user.displayName)

    plan?.let { PlanCard(it) }

    AccountCard {
        SectionTitle(Icons.Filled.CloudSync, "Trạng thái đồng bộ")
        InfoRow("Phiên bản kho", state.revision.toString())
        InfoRow("Đồng bộ lần cuối", formatDate(state.lastSyncAt))
        if (state.quotaBytes > 0) {
            val fraction = (state.usedBytes.toDouble() / state.quotaBytes.toDouble()).coerceIn(0.0, 1.0)
            Text(
                "Đã dùng ${formatBytes(state.usedBytes)} / ${formatBytes(state.quotaBytes)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            LinearProgressIndicator(
                progress = { fraction.toFloat() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                trackColor = MaterialTheme.colorScheme.outlineVariant,
            )
        } else {
            Text(
                "Hạn mức: ${formatBytes(state.usedBytes)} đã dùng",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (state.message != null) {
            Text(
                state.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        Button(
            onClick = { AccountController.syncNow() },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Đồng bộ ngay") }
        Text(
            "Chỉ dữ liệu đã mã hoá được gửi lên máy chủ. Tên tệp và nội dung không rời khỏi thiết bị dưới dạng rõ.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    OutlinedButton(
        onClick = { AccountController.logout() },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Đăng xuất (giữ tệp cục bộ)") }
}

@Composable
private fun SyncingPanel(state: AccountState.Syncing) {
    AccountHeader(state.user.email, state.user.displayName)
    AccountCard {
        SectionTitle(Icons.Filled.CloudSync, "Đang đồng bộ")
        Text(state.phase, style = MaterialTheme.typography.bodyMedium)
        if (state.total > 0) {
            val fraction = (state.done.toDouble() / state.total.toDouble()).coerceIn(0.0, 1.0)
            LinearProgressIndicator(
                progress = { fraction.toFloat() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            )
            Text(
                "${formatBytes(state.done)} / ${formatBytes(state.total)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ErrorPanel(state: AccountState.Error) {
    AccountCard {
        SectionTitle(Icons.Filled.Warning, "Không thể hoàn tất")
        Text(state.message, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = { AccountController.dismissError() }) {
            Text("Quay lại")
        }
    }
}

@Composable
private fun AccountHeader(email: String, displayName: String?) {
    AccountCard {
        Text(
            displayName?.takeIf { it.isNotBlank() } ?: email,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        if (!displayName.isNullOrBlank() && displayName != email) {
            Text(email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AccountCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
private fun WarningCard(text: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
        ),
    ) {
        Row(Modifier.padding(16.dp)) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SectionTitle(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun PasswordField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    visible: Boolean,
    onToggleVisible: (Boolean) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { onToggleVisible(!visible) }) {
                Icon(
                    if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = null,
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ProviderIcon(providerId: String) {
    val logo = when (providerId.lowercase()) {
        "google" -> R.drawable.logo_google
        "microsoft" -> R.drawable.logo_microsoft
        "discord" -> R.drawable.logo_discord
        "telegram" -> R.drawable.logo_telegram
        else -> null
    }
    val background = when (providerId.lowercase()) {
        "google", "microsoft" -> Color.White
        "discord" -> Color(0xFF5865F2)
        "telegram" -> Color(0xFF229ED9)
        else -> MaterialTheme.colorScheme.surface
    }
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) {
            val size = if (providerId.lowercase() == "google" || providerId.lowercase() == "microsoft") 18.dp else 22.dp
            Image(
                painter = painterResource(logo),
                contentDescription = null,
                modifier = Modifier.size(size),
            )
        } else {
            Text(providerId.take(1).uppercase(), style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun validate(email: String, password: String): String? {
    if (!Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$").matches(email.trim())) {
        return "Email không hợp lệ."
    }
    if (password.length < 8) return "Mật khẩu phải có ít nhất 8 ký tự."
    return null
}

/** VND has no minor unit in practice; keep grouping readable for Vietnamese users. */
private fun formatVnd(amount: Long): String {
    val digits = amount.toString()
    val grouped = digits.reversed().chunked(3).joinToString(".").reversed()
    return "$grouped ₫"
}
