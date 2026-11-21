package vn.delify.files.tg

import android.content.Context
import android.util.Log
import vn.delify.files.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class TgMe(val id: Long, val name: String, val username: String?)

sealed interface TgAuth {
    data object Initializing : TgAuth
    data object WaitPhone : TgAuth
    data class WaitCode(
        val type: String?,
        val nextType: String?,
        val timeoutSeconds: Int,
        val codeLength: Int,
    ) : TgAuth

    data class WaitPassword(val hint: String) : TgAuth
    data class Ready(val me: TgMe?) : TgAuth
    data object LoggedOut : TgAuth
    data class Failed(val message: String) : TgAuth
}

class TgException(val code: Int, message: String) : Exception(message) {
    val isFlood: Boolean get() = code == 420
}

/**
 * Minimal TDLib JSON client: one process-wide Telegram session.
 * All requests are correlated through @extra; updates are handled on a background thread.
 */
object TdClient {
    private const val TAG = "TdClient"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val extraCounter = AtomicLong(0)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val _auth = MutableStateFlow<TgAuth>(TgAuth.Initializing)
    val auth: StateFlow<TgAuth> = _auth
    private val _me = MutableStateFlow<TgMe?>(null)
    val me: StateFlow<TgMe?> = _me

    @Volatile
    private var client = 0L

    @Volatile
    private var savedChatId: Long? = null

    @Volatile
    private var lastError: String? = null

    fun init(context: Context) {
        if (!started.compareAndSet(false, true)) return
        filesDirPath = File(context.filesDir, "tdlib").absolutePath
        appCacheDir = context.cacheDir
        if (BuildConfig.TELEGRAM_API_ID == 0 || BuildConfig.TELEGRAM_API_HASH.isBlank()) {
            _auth.value = TgAuth.Failed("Thiếu TELEGRAM_API_ID/TELEGRAM_API_HASH trong local.properties")
            return
        }
        try {
            client = TdNative.create()
        } catch (t: Throwable) {
            Log.e(TAG, "TDLib load failed", t)
            _auth.value = TgAuth.Failed("Không tải được TDLib: ${t.message}")
            return
        }
        val dir = File(context.filesDir, "tdlib")
        dir.mkdirs()
        File(dir, "db").mkdirs()
        File(dir, "files").mkdirs()
        scope.launch { loop() }
    }

    fun isReady(): Boolean = _auth.value is TgAuth.Ready

    fun currentMe(): TgMe? = _me.value

    private fun loop() {
        while (true) {
            val raw = try {
                TdNative.receive(client, 1.0)
            } catch (t: Throwable) {
                Log.e(TAG, "receive failed", t)
                null
            } ?: continue
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            val extra = json.optString("@extra", "")
            if (extra.isNotEmpty()) {
                pending.remove(extra)?.complete(json)
            } else {
                handleUpdate(json)
            }
        }
    }

    private fun handleUpdate(json: JSONObject) {
        when (json.optString("@type")) {
            "updateAuthorizationState" -> {
                val state = json.optJSONObject("authorization_state") ?: return
                Log.d(TAG, "auth state: ${state.optString("@type")}")
                when (state.optString("@type")) {
                    "authorizationStateWaitTdlibParameters" -> sendParameters()
                    "authorizationStateWaitPhoneNumber" -> _auth.value = TgAuth.WaitPhone
                    "authorizationStateWaitCode" -> {
                        val info = state.optJSONObject("code_info")
                        val nextType = info?.optJSONObject("next_type")?.optString("@type")
                        _auth.value = TgAuth.WaitCode(
                            type = info?.optJSONObject("type")?.optString("@type"),
                            nextType = nextType,
                            timeoutSeconds = info?.optInt("timeout", 0) ?: 0,
                            codeLength = codeLength(info?.optJSONObject("type")),
                        )
                    }

                    "authorizationStateWaitPassword" -> {
                        _auth.value = TgAuth.WaitPassword(state.optString("password_hint"))
                    }

                    "authorizationStateReady" -> {
                        scope.launch { refreshMe() }
                    }

                    "authorizationStateLoggingOut", "authorizationStateClosed" -> {
                        _me.value = null
                        _auth.value = TgAuth.LoggedOut
                    }
                }
            }

            "updateConnectionState" -> Unit
            "updateFile" -> Unit
            "updateMessageSendSucceeded" -> Unit
            "updateMessageSendFailed" -> Unit
        }
    }

    private fun codeLength(type: JSONObject?): Int {
        if (type == null) return 0
        return when (type.optString("@type")) {
            "authenticationCodeTypeSms", "authenticationCodeTypeCall",
            "authenticationCodeTypeFlashCall", "authenticationCodeTypeFragment",
            -> type.optInt("length", 0)

            else -> 0
        }
    }

    private fun sendParameters() {
        val dir = File(appFilesDir(), "tdlib")
        val json = JSONObject()
            .put("@type", "setTdlibParameters")
            .put("use_test_dc", false)
            .put("database_directory", File(dir, "db").absolutePath)
            .put("files_directory", File(dir, "files").absolutePath)
            .put("database_encryption_key", "")
            .put("use_file_database", true)
            .put("use_chat_info_database", true)
            .put("use_message_database", true)
            .put("use_secret_chats", false)
            .put("api_id", BuildConfig.TELEGRAM_API_ID)
            .put("api_hash", BuildConfig.TELEGRAM_API_HASH)
            .put("system_language_code", "vi")
            .put("device_model", "Delify Files")
            .put("system_version", "Android " + android.os.Build.VERSION.RELEASE)
            .put("application_version", BuildConfig.VERSION_NAME)
        sendRaw(json)
    }

    @Volatile
    private var filesDirPath: String? = null

    @Volatile
    private var appCacheDir: File? = null

    fun cacheDir(): File = appCacheDir ?: File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp")

    private fun appFilesDir(): File {
        val path = filesDirPath ?: throw IllegalStateException("TdClient chưa init")
        return File(path)
    }

    private fun sendRaw(json: JSONObject) {
        try {
            TdNative.send(client, json.toString())
        } catch (t: Throwable) {
            Log.e(TAG, "send failed: $json", t)
        }
    }

    suspend fun request(json: JSONObject, timeoutMs: Long = 30_000): JSONObject {
        if (client == 0L) throw TgException(0, "TDLib chưa khởi tạo")
        val extra = "r" + extraCounter.incrementAndGet()
        json.put("@extra", extra)
        val deferred = CompletableDeferred<JSONObject>()
        pending[extra] = deferred
        TdNative.send(client, json.toString())
        val result = try {
            withTimeout(timeoutMs) { deferred.await() }
        } finally {
            pending.remove(extra)
        }
        if (result.optString("@type") == "error") {
            val error = TgException(result.optInt("code", 0), result.optString("message", "Telegram error"))
            Log.e(TAG, "TDLib error for ${json.optString("@type")}: ${error.message}")
            throw error
        }
        return result
    }

    suspend fun requestOrThrow(json: JSONObject, timeoutMs: Long = 30_000): JSONObject =
        request(json, timeoutMs)

    private fun t(type: String): JSONObject = JSONObject().put("@type", type)

    suspend fun setPhone(phone: String) {
        requestOrThrow(
            t("setAuthenticationPhoneNumber")
                .put("phone_number", phone)
                .put("settings", JSONObject.NULL)
        )
    }

    suspend fun resendCode() {
        requestOrThrow(
            t("resendAuthenticationCode")
                .put("reason", t("resendCodeReasonUserRequest"))
        )
    }

    suspend fun checkCode(code: String) {
        requestOrThrow(t("checkAuthenticationCode").put("code", code))
    }

    suspend fun checkPassword(password: String) {
        requestOrThrow(t("checkAuthenticationPassword").put("password", password))
    }

    suspend fun logout() {
        savedChatId = null
        requestOrThrow(t("logOut"))
    }

    suspend fun refreshMe(): TgMe? {
        val user = requestOrThrow(t("getMe"))
        val id = user.optString("id").toLongOrNull() ?: user.optLong("id", 0L)
        if (id == 0L) return null
        val first = user.optString("first_name")
        val last = user.optString("last_name")
        val username = user.optJSONObject("usernames")?.optJSONArray("active_usernames")
            ?.optString(0)?.takeIf { it.isNotBlank() }
            ?: user.optString("username").takeIf { it.isNotBlank() }
        val me = TgMe(id, listOf(first, last).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Telegram" }, username)
        Log.d(TAG, "getMe id=$id name=${me.name} username=$username")
        _me.value = me
        _auth.value = TgAuth.Ready(me)
        return me
    }

    suspend fun chatId(): Long {
        savedChatId?.let { return it }
        val me = _me.value ?: refreshMe() ?: throw TgException(0, "Chưa đăng nhập Telegram")
        // Saved Messages is the private chat with yourself. createPrivateChat also loads
        // the chat if it isn't in the local database yet.
        val chat = runCatching {
            requestOrThrow(
                t("createPrivateChat")
                    .put("user_id", me.id)
                    .put("force", true)
            )
        }.onFailure {
            Log.e(TAG, "createPrivateChat failed for user_id=${me.id}", it)
        }.getOrNull()
        var resolved = chat?.optString("id")?.toLongOrNull()
            ?: chat?.optLong("id", 0L)?.takeIf { it != 0L }
            ?: me.id
        Log.d(TAG, "resolved Saved Messages chat_id=$resolved (user_id=${me.id})")
        resolved = ensureChatExists(resolved, me.id)
        savedChatId = resolved
        return resolved
    }

    /**
     * Fresh accounts don't have the Saved Messages chat in their dialog list until a first
     * message is sent, so getChat/getChatHistory fail with "chat not found". Probe the chat
     * and, when missing, send a small bootstrap message to make it appear, then use its id.
     */
    private suspend fun ensureChatExists(candidate: Long, userId: Long): Long {
        val ids = if (candidate == userId) listOf(candidate) else listOf(candidate, userId)
        var lastError: Throwable? = null
        for (id in ids) {
            try {
                requestOrThrow(t("getChat").put("chat_id", id))
                Log.d(TAG, "Saved Messages chat exists: $id")
                return id
            } catch (e: Throwable) {
                lastError = e
                if (!isChatNotFound(e)) {
                    Log.w(TAG, "getChat($id) failed: ${e.message}")
                    continue
                }
                Log.d(TAG, "Saved Messages chat $id missing; sending bootstrap message")
                try {
                    val sent = requestOrThrow(
                        t("sendMessage")
                            .put("chat_id", id)
                            .put("topic_id", JSONObject.NULL)
                            .put("reply_to", JSONObject.NULL)
                            .put("options", JSONObject.NULL)
                            .put("reply_markup", JSONObject.NULL)
                            .put(
                                "input_message_content",
                                t("inputMessageText")
                                    .put(
                                        "text",
                                        t("formattedText")
                                            .put("text", "Delify Files đã kết nối Saved Messages")
                                            .put("entities", JSONArray())
                                    )
                                    .put("link_preview_options", JSONObject.NULL)
                                    .put("clear_draft", false)
                            )
                    )
                    val newId = sent.optString("chat_id").toLongOrNull()
                        ?: sent.optLong("chat_id", 0L).takeIf { it != 0L }
                        ?: id
                    Log.d(TAG, "bootstrap message sent, chat_id=$newId")
                    return newId
                } catch (sendError: Throwable) {
                    Log.e(TAG, "bootstrap sendMessage failed for chat $id", sendError)
                    lastError = sendError
                }
            }
        }
        throw (lastError as? TgException ?: TgException(0, lastError?.message ?: "Không mở được Saved Messages"))
    }

    private fun isChatNotFound(t: Throwable): Boolean {
        val message = t.message ?: return false
        return message.contains("chat not found", ignoreCase = true) ||
            message.contains("CHAT_NOT_FOUND", ignoreCase = true)
    }

    suspend fun history(limit: Int = 100): List<JSONObject> {
        return try {
            historyOnce(chatId(), limit)
        } catch (e: Throwable) {
            if (!isChatNotFound(e)) throw e
            Log.w(TAG, "getChatHistory chat missing, retrying after bootstrap")
            savedChatId = null
            historyOnce(chatId(), limit)
        }
    }

    private suspend fun historyOnce(chat: Long, limit: Int): List<JSONObject> {
        val response = requestOrThrow(
            t("getChatHistory")
                .put("chat_id", chat)
                .put("from_message_id", 0L)
                .put("offset", 0)
                .put("limit", limit)
                .put("only_local", false)
        )
        val arr = response.optJSONArray("messages") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    suspend fun getMessage(messageId: Long): JSONObject? {
        val chat = chatId()
        return runCatching {
            requestOrThrow(
                t("getMessage")
                    .put("chat_id", chat)
                    .put("message_id", messageId)
            )
        }.getOrNull()
    }

    suspend fun deleteMessages(messageIds: List<Long>) {
        if (messageIds.isEmpty()) return
        val arr = JSONArray()
        messageIds.forEach { arr.put(it) }
        requestOrThrow(
            t("deleteMessages")
                .put("chat_id", chatId())
                .put("message_ids", arr)
                .put("revoke", true)
        )
    }

    suspend fun getFile(fileId: String): JSONObject? = runCatching {
        requestOrThrow(t("getFile").put("file_id", fileId.toLong()))
    }.getOrNull()

    suspend fun uploadDocument(
        path: String,
        name: String,
        mime: String,
        onProgress: (Long, Long) -> Unit,
    ): JSONObject {
        val chat = chatId()
        val document = t("inputDocument")
            .put("document", t("inputFileLocal").put("path", path))
            .put("thumbnail", JSONObject.NULL)
            .put("disable_content_type_detection", true)
        val content = t("inputMessageDocument")
            .put("document", document)
            .put("caption", t("formattedText").put("text", "").put("entities", JSONArray()))
        val sent = requestOrThrow(
            t("sendMessage")
                .put("chat_id", chat)
                .put("topic_id", JSONObject.NULL)
                .put("reply_to", JSONObject.NULL)
                .put("options", JSONObject.NULL)
                .put("reply_markup", JSONObject.NULL)
                .put("input_message_content", content)
        )
        val messageId = sent.optString("id").toLongOrNull() ?: sent.optLong("id", 0L)
        if (messageId == 0L) throw TgException(0, "Không gửi được tệp lên Telegram")
        val ref = messageFile(sent)
        val total = ref?.size?.takeIf { it > 0 } ?: File(path).length()
        val deadline = System.currentTimeMillis() + 30 * 60 * 1000
        while (System.currentTimeMillis() < deadline) {
            val current = getMessage(messageId)
            val pendingState = current?.optJSONObject("sending_state")
            if (pendingState?.optString("@type") == "messageSendingStateFailed") {
                throw TgException(
                    pendingState.optInt("error_code", 0),
                    pendingState.optString("error_message", "Telegram từ chối tệp"),
                )
            }
            if (current != null && pendingState == null) {
                val fileId = messageFile(current)?.fileId
                if (fileId != null) {
                    val file = getFile(fileId)
                    val uploaded = uploadedBytes(file)
                    if (uploaded > 0) onProgress(uploaded, total)
                }
                return current
            }
            val fileId = ref?.fileId
            if (fileId != null) {
                val file = getFile(fileId)
                val uploaded = uploadedBytes(file)
                if (uploaded > 0) onProgress(uploaded, if (total > 0) total else uploaded)
            }
            delay(400)
        }
        throw TgException(0, "Tải tệp lên Telegram quá lâu")
    }

    private fun uploadedBytes(file: JSONObject?): Long {
        if (file == null) return 0
        val remote = file.optJSONObject("remote")
        val local = file.optJSONObject("local")
        return remote?.optLong("uploaded_size", 0L)
            ?: local?.optLong("downloaded_size", 0L)
            ?: 0L
    }

    suspend fun downloadRange(fileId: String, offset: Long, count: Int): ByteArray {
        val length = count.coerceAtLeast(1)
        // TDLib limits a single file part; read in at most 512 KiB pieces.
        val out = java.io.ByteArrayOutputStream(length)
        var done = 0
        while (done < length) {
            val partOffset = offset + done
            val partCount = (length - done).coerceAtMost(512 * 1024)
            val file = requestOrThrow(
                t("downloadFile")
                    .put("file_id", fileId.toLong())
                    .put("priority", 1)
                    .put("offset", partOffset)
                    .put("limit", partCount)
                    .put("synchronous", true),
                timeoutMs = 180_000,
            )
            if (file.optString("@type") == "error") throw TgException(file.optInt("code", 0), file.optString("message", "download failed"))
            val part = requestOrThrow(
                t("readFilePart")
                    .put("file_id", fileId.toLong())
                    .put("offset", partOffset)
                    .put("count", partCount)
            )
            val data = part.optString("data", "")
            val bytes = android.util.Base64.decode(data, android.util.Base64.DEFAULT)
            if (bytes.isEmpty()) throw TgException(0, "Không đọc được dữ liệu Telegram")
            out.write(bytes)
            done += bytes.size
            if (bytes.size < partCount) break
        }
        return out.toByteArray()
    }

    suspend fun downloadFull(fileId: String, dest: File, onProgress: (Long) -> Unit) {
        val start = requestOrThrow(
            t("downloadFile")
                .put("file_id", fileId.toLong())
                .put("priority", 1)
                .put("offset", 0)
                .put("limit", 0)
                .put("synchronous", false)
        )
        if (start.optString("@type") == "error") throw TgException(start.optInt("code", 0), start.optString("message", "download failed"))
        val deadline = System.currentTimeMillis() + 60 * 60 * 1000
        while (System.currentTimeMillis() < deadline) {
            val file = getFile(fileId) ?: throw TgException(0, "Không đọc được thông tin tệp")
            val local = file.optJSONObject("local")
            val downloaded = local?.optLong("downloaded_size", 0L) ?: 0L
            val total = file.optLong("size", 0L)
            onProgress(downloaded)
            if (local?.optBoolean("is_downloading_completed", false) == true) {
                val path = local.optString("path")
                if (path.isBlank()) throw TgException(0, "Tệp Telegram chưa sẵn sàng")
                dest.parentFile?.mkdirs()
                File(path).copyTo(dest, overwrite = true)
                onProgress(total)
                return
            }
            if (local?.optBoolean("is_downloading_failed", false) == true) {
                throw TgException(0, "Tải tệp từ Telegram thất bại")
            }
            delay(400)
        }
        throw TgException(0, "Tải tệp từ Telegram quá lâu")
    }

    suspend fun sendTextForTest(): Long {
        val chat = chatId()
        val sent = requestOrThrow(
            t("sendMessage")
                .put("chat_id", chat)
                .put("topic_id", JSONObject.NULL)
                .put("reply_to", JSONObject.NULL)
                .put("options", JSONObject.NULL)
                .put("reply_markup", JSONObject.NULL)
                .put(
                    "input_message_content",
                    t("inputMessageText")
                        .put("text", t("formattedText").put("text", "zipfiles-probe-${System.currentTimeMillis()}").put("entities", JSONArray()))
                        .put("link_preview_options", JSONObject.NULL)
                        .put("clear_draft", false)
                )
        )
        return sent.optString("id").toLongOrNull() ?: sent.optLong("id", 0L)
    }

    fun lastError(): String? = lastError

}

data class TgFileRef(
    val messageId: Long,
    val fileId: String,
    val size: Long,
    val name: String,
    val mime: String,
)

fun messageFile(message: JSONObject): TgFileRef? {
    val messageId = message.optString("id").toLongOrNull() ?: message.optLong("id", 0L)
    if (messageId == 0L) return null
    val content = message.optJSONObject("content") ?: return null
    fun ref(file: JSONObject?, name: String, mime: String): TgFileRef? {
        if (file == null) return null
        val fileId = file.optString("id").takeIf { it.isNotBlank() && it != "0" } ?: return null
        val size = file.optLong("size", file.optLong("expected_size", 0L))
        return TgFileRef(messageId, fileId, size, name, mime)
    }
    return when (content.optString("@type")) {
        "messageDocument" -> {
            val doc = content.optJSONObject("document") ?: return null
            ref(doc.optJSONObject("document"), doc.optString("file_name").ifBlank { "document_$messageId" }, doc.optString("mime_type"))
        }

        "messageVideo" -> {
            val v = content.optJSONObject("video") ?: return null
            ref(v.optJSONObject("video"), v.optString("file_name").ifBlank { "video_$messageId.mp4" }, v.optString("mime_type"))
        }

        "messageAnimation" -> {
            val a = content.optJSONObject("animation") ?: return null
            ref(a.optJSONObject("animation"), a.optString("file_name").ifBlank { "animation_$messageId.mp4" }, a.optString("mime_type"))
        }

        "messageAudio" -> {
            val a = content.optJSONObject("audio") ?: return null
            ref(a.optJSONObject("audio"), a.optString("file_name").ifBlank { "audio_$messageId" }, a.optString("mime_type"))
        }

        "messageVoiceNote" -> {
            val v = content.optJSONObject("voice_note") ?: return null
            ref(v.optJSONObject("voice"), "voice_$messageId.ogg", "audio/ogg")
        }

        "messagePhoto" -> {
            val photo = content.optJSONObject("photo") ?: return null
            val sizes = photo.optJSONArray("sizes") ?: return null
            val best = (0 until sizes.length()).mapNotNull { sizes.optJSONObject(it) }
                .maxByOrNull { it.optJSONObject("photo")?.optLong("size", 0L) ?: 0L } ?: return null
            ref(best.optJSONObject("photo"), "photo_$messageId.jpg", "image/jpeg")
        }

        else -> null
    }
}
