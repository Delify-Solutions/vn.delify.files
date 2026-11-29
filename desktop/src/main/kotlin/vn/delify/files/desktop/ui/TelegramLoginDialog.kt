package vn.delify.files.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch
import vn.delify.files.desktop.GlassPanel
import vn.delify.files.desktop.liquidGlass
import vn.delify.files.desktop.telegram.TdSession
import vn.delify.files.desktop.telegram.TgAuth

/**
 * Telegram login (phone → code → optional 2FA password), driven by TDLib's auth state.
 * The session is stored by TDLib, so this only shows when the stored session is gone or
 * still needs a step.
 */
@Composable
fun TelegramLoginDialog(
    onLoggedIn: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val auth by TdSession.auth.collectAsState()
    val scope = rememberCoroutineScope()
    var phone by remember { mutableStateOf("+84") }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { TdSession.start() }
    LaunchedEffect(auth) {
        val ready = auth as? TgAuth.Ready ?: return@LaunchedEffect
        onLoggedIn(ready.me?.name ?: "Telegram")
    }

    fun submit(action: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            error = null
            runCatching { action() }.onFailure { error = it.message ?: "Lỗi Telegram" }
            busy = false
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        GlassPanel(
            modifier = Modifier.width(420.dp),
            corner = 18.dp,
        ) {
            Column(Modifier.width(420.dp).padding(22.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Đăng nhập Telegram", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, contentDescription = "Đóng")
                    }
                }
                Text(
                    "Tệp được lưu trong Saved Messages của tài khoản này.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(18.dp))

                when (val state = auth) {
                    TgAuth.Initializing -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Đang khởi động TDLib…", style = MaterialTheme.typography.bodyMedium)
                    }

                    TgAuth.WaitPhone -> {
                        Text("Số điện thoại", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = phone,
                            onValueChange = { phone = it },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("+84…") },
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = { submit { TdSession.setPhone(phone.trim()) } },
                            enabled = !busy && phone.length > 6,
                        ) { Text(if (busy) "Đang gửi…" else "Gửi mã") }
                    }

                    is TgAuth.WaitCode -> {
                        val hint = when (state.type) {
                            "authenticationCodeTypeSms" -> "Mã trong SMS"
                            "authenticationCodeTypeCall" -> "Mã đọc qua cuộc gọi"
                            "authenticationCodeTypeFlashCall" -> "Mã hiện trên cuộc gọi nhỡ"
                            "authenticationCodeTypeTelegramMessage" -> "Mã trong ứng dụng Telegram khác"
                            else -> "Mã xác thực"
                        }
                        Text(hint, style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = code,
                            onValueChange = { code = it.filter(Char::isDigit) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text(if (state.codeLength > 0) "6 chữ số" else "Mã") },
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { submit { TdSession.checkCode(code.trim()) } },
                                enabled = !busy && code.isNotBlank(),
                            ) { Text(if (busy) "Đang kiểm tra…" else "Xác nhận") }
                            TextButton(
                                onClick = { submit { TdSession.resendCode() } },
                                enabled = !busy,
                            ) { Text("Gửi lại mã") }
                        }
                    }

                    is TgAuth.WaitPassword -> {
                        Text(
                            if (state.hint.isBlank()) "Mật khẩu xác minh 2 lớp" else "Gợi ý: ${state.hint}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = { submit { TdSession.checkPassword(password) } },
                            enabled = !busy && password.isNotBlank(),
                        ) { Text(if (busy) "Đang kiểm tra…" else "Đăng nhập") }
                    }

                    is TgAuth.Ready -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Đã đăng nhập ${state.me?.name ?: ""}")
                    }

                    TgAuth.LoggedOut -> Text(
                        "Phiên Telegram đã kết thúc. Đăng nhập lại để tiếp tục.",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    is TgAuth.Failed -> Text(
                        state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }

                if (auth is TgAuth.LoggedOut) {
                    Spacer(Modifier.height(14.dp))
                    Button(onClick = { submit { TdSession.setPhone(phone.trim()) } }, enabled = phone.length > 6) {
                        Text("Đăng nhập lại")
                    }
                }
            }
        }
    }
}
