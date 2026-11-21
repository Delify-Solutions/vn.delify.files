package vn.delify.files.ui.telegram

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import vn.delify.files.tg.TdClient
import vn.delify.files.tg.TgAuth
import vn.delify.files.ui.theme.AppBackground
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun TelegramLoginDialog(
    onDismiss: () -> Unit,
    onReady: () -> Unit,
) {
    val context = LocalContext.current
    val auth by TdClient.auth.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var phone by remember { mutableStateOf("+84") }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var secondsLeft by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { TdClient.init(context) }
    LaunchedEffect(auth) {
        val state = auth
        if (state is TgAuth.WaitCode) {
            secondsLeft = state.timeoutSeconds.coerceAtLeast(0)
            while (secondsLeft > 0) {
                delay(1000)
                secondsLeft--
            }
        } else {
            secondsLeft = 0
        }
    }
    LaunchedEffect(auth) {
        if (auth is TgAuth.Ready) onReady()
    }

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (t: Throwable) {
                error = friendlyTelegramError(t)
            } finally {
                busy = false
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = AppBackground) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Send, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Đăng nhập Telegram",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, enabled = !busy) {
                        Icon(Icons.Filled.Close, contentDescription = "Đóng")
                    }
                }

                Text(
                    text = "Đăng nhập bằng tài khoản Telegram để lưu tệp trong Saved Messages. Mã đăng nhập do Telegram gửi, app không lưu mật khẩu.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                when (val state = auth) {
                    is TgAuth.Initializing -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.height(22.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Đang khởi tạo TDLib…")
                    }

                    is TgAuth.WaitPhone -> {
                        OutlinedTextField(
                            value = phone,
                            onValueChange = { phone = it },
                            label = { Text("Số điện thoại (kèm mã quốc gia)") },
                            placeholder = { Text("+849xxxxxxxx") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                run { TdClient.setPhone(normalizePhone(phone)) }
                            },
                            enabled = !busy && phone.count { it.isDigit() } >= 8,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (busy) "Đang gửi…" else "Gửi mã") }
                    }

                    is TgAuth.WaitCode -> {
                        Text(
                            text = "Mã đã được gửi qua ${codeTypeLabel(state.type)}. Nhập mã để tiếp tục.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedTextField(
                            value = code,
                            onValueChange = { code = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Mã xác nhận") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = { run { TdClient.checkCode(code.trim()) } },
                            enabled = !busy && code.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (busy) "Đang kiểm tra…" else "Xác nhận") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { run { TdClient.resendCode() } },
                                enabled = !busy && secondsLeft == 0,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (secondsLeft > 0) "Gửi lại sau ${secondsLeft}s" else "Gửi lại mã")
                            }
                            if (state.nextType?.contains("Call", ignoreCase = true) == true) {
                                OutlinedButton(
                                    onClick = { run { TdClient.resendCode() } },
                                    enabled = !busy && secondsLeft == 0,
                                    modifier = Modifier.weight(1f),
                                ) { Text("Gọi cho tôi") }
                            }
                        }
                    }

                    is TgAuth.WaitPassword -> {
                        Text(
                            text = if (state.hint.isBlank()) {
                                "Tài khoản có xác thực 2 lớp. Nhập mật khẩu Telegram."
                            } else {
                                "Mật khẩu 2FA (gợi ý: ${state.hint})"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("Mật khẩu 2FA") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = { run { TdClient.checkPassword(password) } },
                            enabled = !busy && password.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (busy) "Đang kiểm tra…" else "Xác nhận") }
                    }

                    is TgAuth.Ready -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.height(22.dp))
                            Spacer(Modifier.width(12.dp))
                            Text("Đã đăng nhập${state.me?.name?.let { ": $it" } ?: ""}")
                        }
                    }

                    is TgAuth.LoggedOut -> Text("Đã đăng xuất Telegram.")
                    is TgAuth.Failed -> Text(
                        text = state.message,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                error?.let {
                    Text(text = it, color = MaterialTheme.colorScheme.error)
                }

                if (auth is TgAuth.WaitPhone) {
                    Text(
                        text = "Lưu ý: Telegram có thể gửi mã vào app Telegram đang đăng nhập thay vì SMS.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun normalizePhone(raw: String): String {
    val trimmed = raw.trim().replace(" ", "").replace("-", "").replace("(", "").replace(")", "")
    return if (trimmed.startsWith("+")) {
        "+" + trimmed.drop(1).filter { it.isDigit() }
    } else {
        trimmed.filter { it.isDigit() }
    }
}

private fun codeTypeLabel(nextType: String?): String = when {
    nextType == null -> "SMS/Telegram"
    nextType.contains("Call", ignoreCase = true) && nextType.contains("Flash", ignoreCase = true) -> "cuộc gọi flash"
    nextType.contains("Call", ignoreCase = true) -> "cuộc gọi"
    nextType.contains("TelegramMessage", ignoreCase = true) -> "app Telegram"
    nextType.contains("Sms", ignoreCase = true) -> "SMS"
    nextType.contains("Fragment", ignoreCase = true) -> "SMS (Fragment)"
    else -> "Telegram"
}

private fun friendlyTelegramError(t: Throwable): String {
    val raw = t.message ?: t.javaClass.simpleName
    return when {
        raw.contains("PHONE_NUMBER_INVALID") -> "Số điện thoại không hợp lệ (cần mã quốc gia, ví dụ +84…)"
        raw.contains("PHONE_NUMBER_BANNED") -> "Số điện thoại bị Telegram chặn."
        raw.contains("PHONE_CODE_INVALID") -> "Mã xác nhận không đúng."
        raw.contains("PHONE_CODE_EXPIRED") -> "Mã đã hết hạn, hãy gửi lại."
        raw.contains("PASSWORD_HASH_INVALID") -> "Mật khẩu 2FA không đúng."
        raw.contains("FLOOD_WAIT_") -> "Telegram yêu cầu chờ thêm trước khi thử lại: $raw"
        raw.contains("API_ID_INVALID") -> "api_id/api_hash không hợp lệ."
        else -> raw
    }
}
