package vn.delify.files.desktop.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import okhttp3.HttpUrl.Companion.toHttpUrl
import vn.delify.files.desktop.TransferCenter
import vn.delify.files.sync.AuthResult
import vn.delify.files.sync.ProviderInfo
import vn.delify.files.sync.SyncApiClient
import vn.delify.files.sync.SyncHttpException
import vn.delify.files.sync.SyncState
import vn.delify.files.sync.SyncUser
import vn.delify.files.sync.VaultCrypto
import vn.delify.files.sync.WrongPassphraseException
import java.io.File
import java.io.IOException
import java.net.UnknownHostException
import java.util.Base64
import javax.crypto.SecretKey

enum class VaultStatus { SIGNED_OUT, LOCKED, UNLOCKED }

/** State rendered by the account screen. Secrets (token, passphrase) never enter this model. */
data class AccountUiState(
    val baseUrl: String = SyncApiClient.DEFAULT_BASE_URL,
    val vaultFolder: String = defaultVaultFolder().absolutePath,
    val providers: List<ProviderInfo> = emptyList(),
    val providersError: String? = null,
    val providersLoaded: Boolean = false,
    val user: SyncUser? = null,
    val vault: VaultStatus = VaultStatus.SIGNED_OUT,
    val needsSetup: Boolean = false,
    val busy: Boolean = false,
    val syncing: Boolean = false,
    val status: String? = null,
    val error: String? = null,
    val revision: Long = 0,
    val quotaBytes: Long = 0,
    val usedBytes: Long = 0,
    val lastSyncAt: Long = 0,
    val progress: Float? = null,
)

/**
 * Owns account, vault and sync state for the desktop app.
 *
 * Suspending methods are meant to be called from a coroutine; [state] can be collected from
 * Compose. The vault passphrase and the derived key live only in memory and are cleared by
 * [logout].
 */
class AccountController(
    private val store: AccountStore = AccountStore(),
    private val clientFactory: (String) -> SyncApiClient = { SyncApiClient(it) },
    private val browserOpener: (String) -> Boolean = BrowserLauncher::open,
) {
    private var session: AccountSession = store.loadSession()
    private val _state = MutableStateFlow(
        AccountUiState(
            baseUrl = session.baseUrl,
            vaultFolder = session.vaultFolder,
            revision = session.revision,
            lastSyncAt = session.lastSyncAt,
        ),
    )
    val state: StateFlow<AccountUiState> = _state.asStateFlow()

    private var api: SyncApiClient? = null
    private var passphrase: String? = null
    private var vaultKey: SecretKey? = null
    private var cached: CachedVault? = null
    private val syncMutex = Mutex()

    suspend fun initialize() {
        session = store.loadSession()
        _state.update {
            it.copy(
                baseUrl = session.baseUrl,
                vaultFolder = session.vaultFolder,
                revision = session.revision,
                lastSyncAt = session.lastSyncAt,
            )
        }
        refreshProviders()

        val token = session.token
        val savedUser = session.user
        if (token.isNullOrBlank() || savedUser == null) {
            _state.update { it.copy(user = null, vault = VaultStatus.SIGNED_OUT, needsSetup = false) }
            return
        }
        val client = try {
            ensureClient()
        } catch (t: Throwable) {
            clearAuth("Địa chỉ máy chủ đã lưu không hợp lệ. Hãy nhập lại địa chỉ máy chủ.")
            return
        }
        client.token = token
        try {
            val syncState = client.state()
            val owner = session.vaultOwnerId
            if (owner != null && owner != savedUser.id) {
                // Vault state on disk belongs to another account.
                store.deleteCache()
                session = session.copy(
                    vaultSalt = null,
                    revision = 0,
                    lastSyncAt = 0,
                    folderBaselinePending = false,
                )
            }
            session = session.copy(
                user = savedUser,
                vaultOwnerId = savedUser.id,
                revision = syncState.revision,
                vaultSalt = syncState.vaultSalt ?: session.vaultSalt,
            )
            store.saveSession(session)
            applySignedIn(savedUser, syncState)
        } catch (e: SyncHttpException) {
            if (e.status == 401) {
                clearAuth("Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.")
            } else {
                _state.update {
                    it.copy(
                        user = savedUser,
                        vault = VaultStatus.LOCKED,
                        needsSetup = session.vaultSalt.isNullOrBlank() && session.revision == 0L,
                        revision = session.revision,
                        lastSyncAt = session.lastSyncAt,
                        error = connectionMessage(e),
                    )
                }
            }
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    user = savedUser,
                    vault = VaultStatus.LOCKED,
                    needsSetup = session.vaultSalt.isNullOrBlank() && session.revision == 0L,
                    revision = session.revision,
                    lastSyncAt = session.lastSyncAt,
                    error = connectionMessage(t),
                )
            }
        }
    }

    suspend fun refreshProviders() {
        try {
            val providers = ensureClient().providers()
            _state.update { it.copy(providers = providers, providersError = null, providersLoaded = true) }
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    providers = emptyList(),
                    providersError = "Không tải được danh sách đăng nhập từ máy chủ.",
                    providersLoaded = true,
                )
            }
        }
    }

    /** Returns false when [raw] is not a usable HTTP(S) URL. */
    suspend fun setServerUrl(raw: String): Boolean {
        val normalized = normalizeBaseUrl(raw)
        if (normalized == null) {
            _state.update { it.copy(error = "Địa chỉ máy chủ không hợp lệ.") }
            return false
        }
        if (normalized == session.baseUrl && api != null) {
            refreshProviders()
            return true
        }
        passphrase = null
        vaultKey = null
        cached = null
        store.deleteCache()
        session = AccountSession(baseUrl = normalized, vaultFolder = session.vaultFolder)
        store.saveSession(session)
        api = clientFactory(normalized)
        _state.value = AccountUiState(
            baseUrl = normalized,
            vaultFolder = session.vaultFolder,
            status = "Đã đổi máy chủ. Hãy đăng nhập.",
        )
        refreshProviders()
        return true
    }

    suspend fun signIn(email: String, password: String, register: Boolean) {
        val cleanEmail = email.trim()
        if (cleanEmail.isBlank()) {
            fail("Nhập địa chỉ email.")
            return
        }
        if (password.length < 8) {
            fail("Mật khẩu cần ít nhất 8 ký tự.")
            return
        }
        _state.update {
            it.copy(
                busy = true,
                error = null,
                status = if (register) "Đang tạo tài khoản…" else "Đang đăng nhập…",
                progress = null,
            )
        }
        try {
            val client = ensureClient()
            val result = if (register) {
                client.register(cleanEmail, password)
            } else {
                client.login(cleanEmail, password)
            }
            val syncState = runCatching { client.state() }.getOrNull()
            adoptUser(result, syncState)
            TransferCenter.notify("Đã đăng nhập ${result.user.email}")
        } catch (e: SyncHttpException) {
            _state.update { it.copy(error = authErrorMessage(e), status = null) }
        } catch (t: Throwable) {
            _state.update { it.copy(error = connectionMessage(t), status = null) }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    /**
     * Runs the PKCE flow: loopback server + system browser, then exchanges the code with the
     * DeFiles server. The state parameter is validated by [OAuthCallback] before the code is used.
     */
    suspend fun signInWithOAuth(providerId: String) {
        val provider = _state.value.providers.firstOrNull { it.id == providerId }
        if (provider == null) {
            fail("Nhà cung cấp đăng nhập này chưa được cấu hình trên máy chủ.")
            return
        }
        _state.update {
            it.copy(busy = true, error = null, status = "Đang mở trình duyệt…", progress = null)
        }
        val viaRelay = provider.id.equals("google", ignoreCase = true)
        var expectedState = Pkce.state()
        val verifier = Pkce.verifier()
        val server = LoopbackOAuthServer(expectedState)
        try {
            server.start()
            val url = if (viaRelay) {
                val client = ensureClient()
                client.startRelayOAuth(
                    provider = provider.id,
                    appRedirect = server.redirectUri,
                    deviceName = "DeFiles desktop",
                ).also {
                    expectedState = it.state
                    server.expectedState = it.state
                }.url
            } else {
                Pkce.authorizationUrl(
                    provider = provider,
                    redirectUri = server.redirectUri,
                    codeChallenge = Pkce.challenge(verifier),
                    state = expectedState,
                )
            }
            if (!browserOpener(url)) {
                fail("Không mở được trình duyệt. Hãy mở liên kết đăng nhập thủ công.")
                return
            }
            _state.update {
                it.copy(status = "Đang chờ đăng nhập trên trình duyệt (tối đa 2 phút)…")
            }
            val callback = try {
                server.await()
            } catch (e: TimeoutCancellationException) {
                fail("Hết thời gian chờ đăng nhập (2 phút). Vui lòng thử lại.")
                return
            }
            when (callback) {
                is OAuthCallbackResult.Failure -> {
                    fail(callback.message)
                    return
                }
                is OAuthCallbackResult.Code -> {
                    _state.update { it.copy(status = "Đang xác thực với máy chủ…") }
                    val client = ensureClient()
                    val result = if (viaRelay) {
                        client.redeemRelay(callback.code)
                    } else {
                        client.oauth(
                            provider = provider.id,
                            code = callback.code,
                            codeVerifier = verifier,
                            redirectUri = server.redirectUri,
                        )
                    }
                    val syncState = runCatching { client.state() }.getOrNull()
                    adoptUser(result, syncState)
                    TransferCenter.notify("Đã đăng nhập ${result.user.email}")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncHttpException) {
            _state.update { it.copy(error = authErrorMessage(e), status = null) }
        } catch (t: Throwable) {
            _state.update { it.copy(error = connectionMessage(t), status = null) }
        } finally {
            server.close()
            _state.update { it.copy(busy = false) }
        }
    }

    suspend fun setupVault(candidate: String, confirmation: String) {
        val user = _state.value.user ?: return
        if (candidate.length < 8) {
            fail("Mã khoá cần ít nhất 8 ký tự.")
            return
        }
        if (candidate != confirmation) {
            fail("Hai mã khoá không khớp.")
            return
        }
        _state.update { it.copy(busy = true, error = null, status = "Đang tạo kho mã hoá…") }
        try {
            val client = ensureClient()
            val syncState = client.state()
            if (!syncState.vaultSalt.isNullOrBlank()) {
                _state.update { it.copy(needsSetup = false, status = null) }
                fail("Kho đã được thiết lập. Hãy mở khoá bằng mã khoá hiện có.")
                return
            }
            if (client.getManifest().isNotEmpty()) {
                fail("Kho trên máy chủ đã có dữ liệu. Hãy mở khoá bằng mã khoá hiện có.")
                return
            }
            val cacheSalt = store.cacheSalt()
            val saltText = syncState.vaultSalt?.takeIf { it.isNotBlank() }
                ?: session.vaultSalt
                ?: cacheSalt?.let(::encodeSalt)
            val saltBytes = saltText?.let(::decodeSalt) ?: VaultCrypto.generateSalt()
            val key = VaultCrypto.deriveKey(candidate, saltBytes)
            val existingCache = if (store.cacheFile.isFile) store.readCache(key) else null
            passphrase = candidate
            vaultKey = key
            cached = existingCache
            session = session.copy(
                vaultOwnerId = user.id,
                vaultSalt = encodeSalt(saltBytes),
                revision = syncState.revision,
            )
            store.saveSession(session)
            _state.update {
                it.copy(
                    vault = VaultStatus.UNLOCKED,
                    needsSetup = false,
                    revision = syncState.revision,
                    quotaBytes = syncState.quotaBytes,
                    usedBytes = syncState.usedBytes,
                    lastSyncAt = session.lastSyncAt,
                    status = "Đã tạo kho mã hoá. Hãy đồng bộ để sao lưu tệp.",
                    error = null,
                )
            }
            TransferCenter.notify("Đã tạo kho mã hoá")
        } catch (e: WrongPassphraseException) {
            fail("Bộ nhớ đệm cục bộ được tạo bằng mã khoá khác. Hãy dùng đúng mã khoá cũ.")
        } catch (e: SyncHttpException) {
            fail(connectionMessage(e))
        } catch (t: Throwable) {
            fail(connectionMessage(t))
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    suspend fun unlock(candidate: String) {
        val user = _state.value.user ?: return
        if (candidate.isEmpty()) {
            fail("Nhập mã khoá.")
            return
        }
        _state.update { it.copy(busy = true, error = null, status = "Đang mở khoá…") }
        try {
            val client = ensureClient()
            val syncState = client.state()
            val cacheSalt = store.cacheSalt()
            val saltText = syncState.vaultSalt?.takeIf { it.isNotBlank() }
                ?: session.vaultSalt
                ?: cacheSalt?.let(::encodeSalt)
            if (saltText == null) {
                _state.update { it.copy(needsSetup = true, status = null) }
                fail("Kho chưa được thiết lập trên tài khoản này.")
                return
            }
            val key = VaultCrypto.deriveKey(candidate, decodeSalt(saltText))
            val remoteBytes = client.getManifest()
            val remoteManifest = if (remoteBytes.isNotEmpty()) {
                VaultCrypto.decryptManifest(remoteBytes, key)
            } else {
                null
            }
            var cache: CachedVault? = null
            if (store.cacheFile.isFile) {
                cache = try {
                    store.readCache(key)
                } catch (e: WrongPassphraseException) {
                    if (remoteBytes.isEmpty()) throw e
                    // The key authenticates the remote manifest, so the local cache is stale.
                    store.deleteCache()
                    null
                } catch (e: Exception) {
                    store.deleteCache()
                    null
                }
            }
            var baselineFromRemote = false
            if (cache == null && remoteManifest != null) {
                cache = CachedVault(
                    revision = syncState.revision,
                    salt = saltText,
                    manifest = remoteManifest,
                    refs = emptyMap(),
                )
                baselineFromRemote = true
            }
            passphrase = candidate
            vaultKey = key
            cached = cache
            session = session.copy(
                vaultOwnerId = user.id,
                vaultSalt = saltText,
                revision = syncState.revision,
                folderBaselinePending = session.folderBaselinePending || baselineFromRemote,
            )
            store.saveSession(session)
            _state.update {
                it.copy(
                    vault = VaultStatus.UNLOCKED,
                    needsSetup = false,
                    revision = syncState.revision,
                    quotaBytes = syncState.quotaBytes,
                    usedBytes = syncState.usedBytes,
                    lastSyncAt = session.lastSyncAt,
                    status = "Đã mở khoá.",
                    error = null,
                )
            }
        } catch (e: WrongPassphraseException) {
            fail("Sai mã khoá. Kho chỉ có thể mở bằng đúng mã khoá đã tạo.")
        } catch (e: SyncHttpException) {
            fail(connectionMessage(e))
        } catch (t: Throwable) {
            fail(connectionMessage(t))
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    /** Clears the token, passphrase and key; files and the sync revision stay on disk. */
    fun logout() {
        session = store.clearSession(session)
        api?.token = null
        passphrase = null
        vaultKey = null
        cached = null
        _state.update {
            it.copy(
                user = null,
                vault = VaultStatus.SIGNED_OUT,
                needsSetup = false,
                busy = false,
                syncing = false,
                status = "Đã đăng xuất. Tệp cục bộ và bản sửa đổi đã đồng bộ vẫn được giữ.",
                error = null,
                progress = null,
            )
        }
        TransferCenter.notify("Đã đăng xuất")
    }

    /** Changes the vault folder; the next sync pulls the vault into the new location. */
    fun setVaultFolder(directory: File): String? {
        val target = directory.absoluteFile
        if (!target.exists() && !target.mkdirs()) {
            val message = "Không tạo được thư mục ${target.absolutePath}"
            _state.update { it.copy(error = message) }
            return message
        }
        if (!target.isDirectory) {
            val message = "Đường dẫn này không phải thư mục."
            _state.update { it.copy(error = message) }
            return message
        }
        if (target.absolutePath == session.vaultFolder) return null
        val needsBaseline = session.revision > 0 || cached != null
        session = session.copy(
            vaultFolder = target.absolutePath,
            folderBaselinePending = session.folderBaselinePending || needsBaseline,
        )
        store.saveSession(session)
        _state.update {
            it.copy(
                vaultFolder = target.absolutePath,
                status = if (needsBaseline) {
                    "Đã đổi thư mục kho. Lần đồng bộ tới sẽ tải kho về thư mục mới."
                } else {
                    "Đã đặt thư mục kho."
                },
                error = null,
            )
        }
        return null
    }

    suspend fun syncNow() {
        if (_state.value.syncing) return
        if (!syncMutex.tryLock()) return
        val transferId = TransferCenter.begin("Đồng bộ kho")
        try {
            val user = _state.value.user
            val pass = passphrase
            if (user == null || pass == null || vaultKey == null) {
                fail("Hãy đăng nhập và mở khoá trước khi đồng bộ.")
                TransferCenter.error(transferId, "Chưa mở khoá kho")
                return
            }
            val directory = File(session.vaultFolder)
            if (!directory.isDirectory && !directory.mkdirs()) {
                fail("Không tạo được thư mục kho ${directory.absolutePath}")
                TransferCenter.error(transferId, "Không tạo được thư mục kho")
                return
            }
            _state.update {
                it.copy(
                    syncing = true,
                    busy = true,
                    error = null,
                    status = "Đang đồng bộ…",
                    progress = null,
                )
            }
            val client = ensureClient()
            val outcome = VaultSyncService(
                client = client,
                vaultDir = directory,
                passphrase = pass,
                key = vaultKey!!,
                saltHint = session.vaultSalt.orEmpty(),
                cache = cached,
                preserveMissing = session.folderBaselinePending,
                onProgress = { progress ->
                    _state.update {
                        it.copy(
                            status = progress.phase,
                            progress = if (progress.total > 0) {
                                (progress.done.toFloat() / progress.total.toFloat()).coerceIn(0f, 1f)
                            } else {
                                null
                            },
                        )
                    }
                    if (progress.total > 0 && progress.phase.startsWith("Mã hoá")) {
                        TransferCenter.progress(transferId, progress.done, progress.total)
                    } else {
                        TransferCenter.note(transferId, progress.phase)
                    }
                },
            ).sync()

            val finalSalt = outcome.salt.takeIf { it.isNotBlank() }
                ?: session.vaultSalt
                ?: encodeSalt(VaultCrypto.generateSalt())
            val newKey = VaultCrypto.deriveKey(pass, decodeSalt(finalSalt))
            val nextCache = CachedVault(
                revision = outcome.revision,
                salt = finalSalt,
                manifest = outcome.manifest,
                refs = outcome.refs,
                remoteOnly = outcome.remoteOnly,
            )
            var cacheSaved = true
            try {
                store.writeCache(nextCache, newKey)
            } catch (t: Throwable) {
                cacheSaved = false
            }
            cached = nextCache
            vaultKey = newKey
            val timestamp = System.currentTimeMillis()
            session = session.copy(
                vaultOwnerId = user.id,
                vaultSalt = finalSalt,
                revision = outcome.revision,
                lastSyncAt = timestamp,
                folderBaselinePending = false,
            )
            store.saveSession(session)
            _state.update {
                it.copy(
                    revision = outcome.revision,
                    quotaBytes = outcome.quotaBytes,
                    usedBytes = outcome.usedBytes,
                    lastSyncAt = timestamp,
                    status = if (cacheSaved) outcome.message else "${outcome.message} Không ghi được bộ nhớ đệm cục bộ.",
                    error = null,
                    progress = null,
                )
            }
            TransferCenter.success(transferId, outcome.message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: WrongPassphraseException) {
            fail("Sai mã khoá. Kho chỉ có thể mở bằng đúng mã khoá đã tạo.")
            TransferCenter.error(transferId, "Sai mã khoá")
        } catch (e: SyncHttpException) {
            if (e.status == 401) {
                clearAuth("Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.")
            } else {
                fail(connectionMessage(e))
            }
            TransferCenter.error(transferId, connectionMessage(e))
        } catch (t: Throwable) {
            fail(connectionMessage(t))
            TransferCenter.error(transferId, connectionMessage(t))
        } finally {
            _state.update { it.copy(syncing = false, busy = false, progress = null) }
            syncMutex.unlock()
        }
    }

    private fun adoptUser(result: AuthResult, syncState: SyncState?) {
        val previousOwner = session.vaultOwnerId
        if (previousOwner != null && previousOwner != result.user.id) {
            passphrase = null
            vaultKey = null
            cached = null
            store.deleteCache()
            session = session.copy(
                vaultSalt = null,
                revision = 0,
                lastSyncAt = 0,
                folderBaselinePending = false,
            )
        }
        session = session.copy(
            token = result.token,
            user = result.user,
            vaultOwnerId = result.user.id,
            revision = syncState?.revision ?: session.revision,
            vaultSalt = syncState?.vaultSalt ?: session.vaultSalt,
        )
        store.saveSession(session)
        applySignedIn(result.user, syncState)
        _state.update { it.copy(status = "Đã đăng nhập ${result.user.email}") }
    }

    private fun applySignedIn(user: SyncUser, syncState: SyncState?) {
        val salt = syncState?.vaultSalt?.takeIf { it.isNotBlank() } ?: session.vaultSalt
        val revision = syncState?.revision ?: session.revision
        _state.update {
            it.copy(
                user = user,
                vault = VaultStatus.LOCKED,
                needsSetup = salt.isNullOrBlank() && revision == 0L,
                revision = revision,
                quotaBytes = syncState?.quotaBytes ?: it.quotaBytes,
                usedBytes = syncState?.usedBytes ?: it.usedBytes,
                lastSyncAt = session.lastSyncAt,
                error = null,
                status = null,
            )
        }
    }

    private fun clearAuth(message: String) {
        session = store.clearSession(session)
        api?.token = null
        passphrase = null
        vaultKey = null
        cached = null
        _state.update {
            it.copy(
                user = null,
                vault = VaultStatus.SIGNED_OUT,
                needsSetup = false,
                busy = false,
                syncing = false,
                error = message,
                status = null,
                progress = null,
            )
        }
    }

    private fun ensureClient(): SyncApiClient {
        val current = api
        if (current != null) return current
        return clientFactory(session.baseUrl).also { client ->
            session.token?.takeIf { it.isNotBlank() }?.let { client.token = it }
            api = client
        }
    }

    private fun fail(message: String) {
        _state.update { it.copy(error = message, status = null, busy = false) }
    }

    private fun normalizeBaseUrl(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "http://$trimmed"
        return runCatching { withScheme.toHttpUrl().toString().trimEnd('/') }.getOrNull()
    }

    private fun encodeSalt(salt: ByteArray): String = Base64.getEncoder().encodeToString(salt)

    private fun decodeSalt(value: String): ByteArray {
        return try {
            Base64.getDecoder().decode(value)
        } catch (e: IllegalArgumentException) {
            try {
                Base64.getUrlDecoder().decode(value)
            } catch (urlError: IllegalArgumentException) {
                throw IllegalStateException("Máy chủ trả về vaultSalt không hợp lệ", urlError)
            }
        }
    }

    private fun authErrorMessage(error: SyncHttpException): String = when (error.code) {
        "email_taken" -> "Email này đã có tài khoản. Hãy chuyển sang Đăng nhập."
        "invalid_credentials" -> "Email hoặc mật khẩu không đúng."
        "invalid_password" -> "Mật khẩu cần ít nhất 8 ký tự."
        "invalid_email" -> "Địa chỉ email không hợp lệ."
        "provider_not_configured" -> "Nhà cung cấp đăng nhập này chưa được cấu hình trên máy chủ."
        "invalid_redirect_uri" -> "Máy chủ chưa cho phép địa chỉ callback trên máy này."
        "oauth_failed" -> "Đăng nhập qua nhà cung cấp thất bại. Vui lòng thử lại."
        else -> if (error.status == 401) {
            "Email hoặc mật khẩu không đúng."
        } else {
            connectionMessage(error)
        }
    }

    private fun connectionMessage(t: Throwable): String = when {
        t is WrongPassphraseException -> "Sai mã khoá hoặc kho được tạo bằng mã khoá khác."
        t is SyncHttpException -> when (t.status) {
            401 -> "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại."
            403 -> "Tài khoản không có quyền thực hiện thao tác này."
            404 -> "Không tìm thấy dữ liệu trên máy chủ."
            409 -> "Kho đang được thiết bị khác cập nhật. Hãy thử đồng bộ lại."
            413 -> "Kho đã vượt hạn mức lưu trữ của tài khoản."
            429 -> "Máy chủ đang giới hạn yêu cầu. Thử lại sau."
            else -> "Máy chủ trả về lỗi ${t.status}."
        }
        t is UnknownHostException -> "Không tìm thấy máy chủ. Kiểm tra địa chỉ máy chủ."
        t is IOException -> "Không kết nối được máy chủ đồng bộ."
        else -> t.message?.takeIf { it.isNotBlank() } ?: "Đã xảy ra lỗi."
    }
}
