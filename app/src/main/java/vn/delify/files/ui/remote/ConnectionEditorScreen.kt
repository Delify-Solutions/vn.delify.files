package vn.delify.files.ui.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vn.delify.files.R
import vn.delify.files.data.Connection
import vn.delify.files.data.ConnectionStore
import vn.delify.files.data.ProviderType
import vn.delify.files.data.StoragePresets
import vn.delify.files.tg.TdClient
import vn.delify.files.tg.TgAuth
import vn.delify.files.ui.telegram.TelegramLoginDialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.delify.files.data.remote.RemoteFactory
import vn.delify.files.util.humanizeError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionEditorScreen(
    connectionId: String?,
    presetId: String? = null,
    onBack: () -> Unit,
    onSaved: (Connection) -> Unit,
    snackbar: (String) -> Unit,
) {
    val existing = remember(connectionId) { connectionId?.let { ConnectionStore.get(it) } }
    val preset = remember(connectionId, presetId) {
        if (connectionId == null) presetId?.let { StoragePresets.byId(it) } else null
    }
    val connectionUuid = remember(connectionId) { connectionId ?: UUID.randomUUID().toString() }

    var name by remember { mutableStateOf(existing?.name ?: preset?.title.orEmpty()) }
    var type by remember { mutableStateOf(existing?.type ?: preset?.type ?: ProviderType.S3) }
    var endpoint by remember { mutableStateOf(existing?.endpoint ?: preset?.endpoint.orEmpty()) }
    var bucket by remember { mutableStateOf(existing?.bucket.orEmpty()) }
    var accessKey by remember { mutableStateOf(existing?.accessKey.orEmpty()) }
    var secretKey by remember { mutableStateOf(existing?.secretKey.orEmpty()) }
    var sessionToken by remember { mutableStateOf(existing?.sessionToken.orEmpty()) }
    var region by remember { mutableStateOf(existing?.region ?: preset?.region.orEmpty()) }
    var basePath by remember { mutableStateOf(existing?.basePath ?: preset?.basePath.orEmpty()) }
    var pathStyle by remember { mutableStateOf(existing?.pathStyle ?: preset?.pathStyle ?: true) }
    var encryptUploads by remember { mutableStateOf(existing?.encryptUploads ?: false) }

    var showTelegramLogin by remember { mutableStateOf(false) }
    var showSecret by remember { mutableStateOf(false) }
    var providerExpanded by remember { mutableStateOf(false) }

    var testDialogVisible by remember { mutableStateOf(false) }
    var testRunning by remember { mutableStateOf(false) }
    var testLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var testSuccess by remember { mutableStateOf<Boolean?>(null) }

    val scope = rememberCoroutineScope()

    val requiredMessage = stringResource(R.string.conn_required_fields)
    val invalidUrlMessage = stringResource(R.string.conn_invalid_url)
    val savedMessage = stringResource(R.string.conn_saved)
    val testRunningMessage = stringResource(R.string.test_running)
    val testOkMessage = stringResource(R.string.test_ok)
    val testFailedMessage = stringResource(R.string.test_failed)

    fun currentConnection(): Connection = Connection(
        id = connectionUuid,
        name = name.trim(),
        type = type,
        endpoint = endpoint.trim(),
        bucket = bucket.trim(),
        accessKey = accessKey.trim(),
        secretKey = secretKey,
        sessionToken = sessionToken.trim(),
        region = region.trim(),
        basePath = basePath.trim().trimStart('/'),
        pathStyle = pathStyle,
        encryptUploads = encryptUploads,
    )

    fun validate(connection: Connection): String? {
        if (connection.type == ProviderType.TELEGRAM) {
            return if (connection.name.isBlank()) requiredMessage else null
        }
        if (connection.name.isBlank() || connection.endpoint.isBlank()) return requiredMessage
        if (!connection.endpoint.startsWith("http://") && !connection.endpoint.startsWith("https://")) {
            return invalidUrlMessage
        }
        if (connection.type == ProviderType.S3 &&
            (connection.bucket.isBlank() || connection.accessKey.isBlank() || connection.secretKey.isBlank())
        ) {
            return requiredMessage
        }
        return null
    }

    fun save() {
        val connection = currentConnection()
        if (connection.type == ProviderType.TELEGRAM && !TdClient.isReady()) {
            snackbar("Cần đăng nhập Telegram trước khi lưu")
            return
        }
        val error = validate(connection)
        if (error != null) {
            snackbar(error)
            return
        }
        ConnectionStore.save(connection)
        snackbar(savedMessage)
        onSaved(connection)
    }

    fun runTest() {
        val connection = currentConnection()
        testLines = emptyList()
        testSuccess = null
        testRunning = true
        testDialogVisible = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val lines = ArrayList<String>()
                try {
                    val client = RemoteFactory.create(connection)
                    try {
                        client.test { line ->
                            lines.add(line)
                            testLines = ArrayList(lines)
                        }
                    } finally {
                        client.close()
                    }
                } catch (t: Throwable) {
                    lines.add(humanizeError(t))
                    testLines = ArrayList(lines)
                    false
                }
            }
            testSuccess = result
            testRunning = false
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(if (existing != null) R.string.edit_connection else R.string.add_connection),
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = { runTest() },
                        enabled = !testRunning,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.action_test))
                    }
                    Button(
                        onClick = { save() },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.action_save))
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.conn_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            ExposedDropdownMenuBox(
                expanded = providerExpanded,
                onExpandedChange = { providerExpanded = it },
            ) {
                OutlinedTextField(
                    value = when (type) {
                        ProviderType.S3 -> stringResource(R.string.provider_s3)
                        ProviderType.WEBDAV -> stringResource(R.string.provider_webdav)
                        ProviderType.TELEGRAM -> "Telegram (Saved Messages)"
                    },
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.conn_provider)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = providerExpanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(),
                )
                ExposedDropdownMenu(
                    expanded = providerExpanded,
                    onDismissRequest = { providerExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.provider_s3)) },
                        onClick = {
                            type = ProviderType.S3
                            providerExpanded = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.provider_webdav)) },
                        onClick = {
                            type = ProviderType.WEBDAV
                            providerExpanded = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Telegram (Saved Messages)") },
                        onClick = {
                            type = ProviderType.TELEGRAM
                            providerExpanded = false
                        },
                    )
                }
            }

            if (type != ProviderType.TELEGRAM) {
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = { Text(stringResource(R.string.conn_endpoint)) },
                    placeholder = {
                        Text(stringResource(R.string.conn_endpoint_hint))
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (type == ProviderType.S3) {
                OutlinedTextField(
                    value = bucket,
                    onValueChange = { bucket = it },
                    label = { Text(stringResource(R.string.conn_bucket)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = accessKey,
                    onValueChange = { accessKey = it },
                    label = { Text(stringResource(R.string.conn_access_key)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = secretKey,
                    onValueChange = { secretKey = it },
                    label = { Text(stringResource(R.string.conn_secret_key)) },
                    singleLine = true,
                    visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showSecret = !showSecret }) {
                            Icon(
                                imageVector = if (showSecret) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = null,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = sessionToken,
                    onValueChange = { sessionToken = it },
                    label = { Text(stringResource(R.string.conn_session_token)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = region,
                    onValueChange = { region = it },
                    label = { Text(stringResource(R.string.conn_region)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = basePath,
                    onValueChange = { basePath = it },
                    label = { Text(stringResource(R.string.conn_base_path)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.conn_path_style),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = pathStyle, onCheckedChange = { pathStyle = it })
                }
            } else if (type == ProviderType.WEBDAV) {
                OutlinedTextField(
                    value = accessKey,
                    onValueChange = { accessKey = it },
                    label = { Text(stringResource(R.string.conn_webdav_user)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = secretKey,
                    onValueChange = { secretKey = it },
                    label = { Text(stringResource(R.string.conn_webdav_pass)) },
                    singleLine = true,
                    visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showSecret = !showSecret }) {
                            Icon(
                                imageVector = if (showSecret) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = null,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = basePath,
                    onValueChange = { basePath = it },
                    label = { Text(stringResource(R.string.conn_base_path)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (type == ProviderType.TELEGRAM) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Telegram",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Tệp được lưu phẳng trong Saved Messages của tài khoản. Không có thư mục thật.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        val loginState by TdClient.auth.collectAsStateWithLifecycle()
                        Text(
                            text = when (val st = loginState) {
                                is TgAuth.Ready -> "Đã đăng nhập: ${st.me?.name ?: "Telegram"}"
                                is TgAuth.WaitPhone -> "Chưa đăng nhập"
                                is TgAuth.WaitCode -> "Đang chờ mã xác nhận"
                                is TgAuth.WaitPassword -> "Đang chờ mật khẩu 2FA"
                                is TgAuth.Failed -> st.message
                                is TgAuth.LoggedOut -> "Đã đăng xuất"
                                is TgAuth.Initializing -> "Đang khởi tạo…"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { showTelegramLogin = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (loginState is TgAuth.Ready) "Đăng nhập tài khoản khác" else "Đăng nhập Telegram")
                        }
                        if (loginState is TgAuth.Ready) {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        runCatching { TdClient.logout() }
                                            .onFailure { snackbar(it.message ?: "Đăng xuất thất bại") }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Đăng xuất Telegram") }
                        }
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Mã hoá khi tải lên",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "Tệp được mã hoá trước khi gửi lên máy chủ.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = encryptUploads, onCheckedChange = { encryptUploads = it })
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Mã khoá không được lưu; app sẽ hỏi khi tải lên/xem tệp.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    if (showTelegramLogin) {
        TelegramLoginDialog(
            onDismiss = { showTelegramLogin = false },
            onReady = { showTelegramLogin = false },
        )
    }

    if (testDialogVisible) {
        AlertDialog(
            onDismissRequest = { if (!testRunning) testDialogVisible = false },
            title = { Text(stringResource(R.string.action_test)) },
            text = {
                Column {
                    if (testRunning) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = testRunningMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (testLines.isEmpty() && !testRunning && testSuccess != true) {
                        Text(
                            text = testFailedMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            testLines.forEach { line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    val success = testSuccess
                    if (success != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if (success) testOkMessage else testFailedMessage,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (success) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { testDialogVisible = false },
                    enabled = !testRunning,
                ) {
                    Text(stringResource(R.string.action_close))
                }
            },
        )
    }
}
