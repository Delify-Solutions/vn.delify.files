package vn.delify.files.data.account

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import vn.delify.files.crypto.EncFile
import vn.delify.files.data.LibraryFolder
import vn.delify.files.data.LibraryItem
import vn.delify.files.data.LibrarySource
import vn.delify.files.data.LibraryStore
import vn.delify.files.sync.AccountPlan
import vn.delify.files.sync.AuthResult
import vn.delify.files.sync.ProviderInfo
import vn.delify.files.sync.SyncApiClient
import vn.delify.files.sync.SyncEngine
import vn.delify.files.sync.SyncHttpException
import vn.delify.files.sync.SyncState
import vn.delify.files.sync.SyncUser
import vn.delify.files.sync.VaultCrypto
import vn.delify.files.sync.VaultManifest
import vn.delify.files.sync.VaultNode
import vn.delify.files.sync.WrongPassphraseException
import vn.delify.files.util.humanizeError
import vn.delify.files.util.mimeTypeFor
import vn.delify.files.util.safeName
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.Base64
import java.util.UUID
import javax.crypto.SecretKey

/** Observable state of the account and encrypted vault. */
sealed interface AccountState {
    data object SignedOut : AccountState

    /** Signed in, but the account has no vault yet and needs a passphrase. */
    data class NeedsVault(val user: SyncUser) : AccountState

    /** Signed in with an existing vault; the passphrase is needed to decrypt it. */
    data class NeedsUnlock(
        val user: SyncUser,
        val message: String? = null,
    ) : AccountState

    data class Unlocked(
        val user: SyncUser,
        val revision: Long,
        val quotaBytes: Long = 0,
        val usedBytes: Long = 0,
        val lastSyncAt: Long = 0,
        val message: String? = null,
    ) : AccountState

    data class Syncing(
        val user: SyncUser,
        val phase: String,
        val done: Long = 0,
        val total: Long = 0,
    ) : AccountState

    data class Error(
        val message: String,
        val previous: AccountState? = null,
    ) : AccountState
}

/**
 * Owns the account session, vault passphrase (memory only), and encrypted sync.
 *
 * Passphrases never leave the device and are not persisted. The server only receives
 * ciphertext produced by [VaultCrypto] and [EncFile].
 */
object AccountController {
    private const val OAUTH_STATE_TTL_MS = 10 * 60 * 1000L
    private const val EMAIL_PATTERN = "^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val syncMutex = Mutex()

    private val _state = MutableStateFlow<AccountState>(AccountState.SignedOut)
    val state: StateFlow<AccountState> = _state

    private val _providers = MutableStateFlow<List<ProviderInfo>>(emptyList())
    val providers: StateFlow<List<ProviderInfo>> = _providers

    /**
     * Availability of the sign-in methods on the configured server: reachable at all,
     * and which providers it actually enabled. The screen shows only what works.
     */
    data class ProviderStatus(
        val loading: Boolean = false,
        val reachable: Boolean? = null,
        val error: String? = null,
    )

    private val _providerStatus = MutableStateFlow(ProviderStatus())
    val providerStatus: StateFlow<ProviderStatus> = _providerStatus

    /** Server-decided plan; drives premium gating and ad visibility. */
    private val _plan = MutableStateFlow<AccountPlan?>(null)
    val plan: StateFlow<AccountPlan?> = _plan

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private lateinit var appContext: Context
    private lateinit var store: AccountStore
    private var initialized = false

    private var api: SyncApiClient? = null
    private var currentUser: SyncUser? = null

    private var passphrase: String? = null
    private var vaultKey: SecretKey? = null
    private var vaultSalt: ByteArray? = null
    private var cachedVault: CachedVault? = null

    val serverUrl: String
        get() = if (initialized) store.baseUrl else AccountStore.DEFAULT_BASE_URL

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        store = AccountStore(appContext)

        val token = store.token
        val savedUser = store.savedUser()
        if (token != null && savedUser != null) {
            currentUser = savedUser
            api = SyncApiClient(store.baseUrl).also { it.token = token }
            _state.value = if (store.vaultSalt != null) {
                AccountState.NeedsUnlock(savedUser)
            } else {
                AccountState.NeedsVault(savedUser)
            }
            scope.launch { restoreSession(savedUser) }
        }
        scope.launch { loadProviders() }
    }

    fun refreshProviders() {
        if (!initialized) return
        scope.launch { loadProviders() }
    }

    private suspend fun restoreSession(user: SyncUser) {
        val client = api ?: return
        val remote = runCatching { withContext(Dispatchers.IO) { client.state() } }.getOrNull()
        if (remote == null) {
            // Offline: still surface the cached plan so premium UI does not flicker to free.
            refreshPlan(client)
            return
        }
        if (currentUser?.id != user.id) return
        val owner = store.vaultOwnerId
        if (owner != null && owner != user.id) {
            // The stored vault metadata belongs to a different account.
            store.forgetVault()
        }
        store.vaultOwnerId = user.id
        val salt = remote.vaultSalt
        if (!salt.isNullOrBlank()) {
            store.setVaultMeta(salt, remote.revision)
            if (_state.value !is AccountState.Unlocked) {
                _state.value = AccountState.NeedsUnlock(user)
            }
        } else {
            store.setVaultMeta(null, 0)
            if (_state.value !is AccountState.Unlocked) {
                _state.value = AccountState.NeedsVault(user)
            }
        }
        refreshPlan(client)
    }

    fun setBaseUrl(raw: String): Boolean {
        if (!initialized) return false
        val normalized = normalizeBaseUrl(raw) ?: return false
        if (normalized == store.baseUrl) return true
        if (store.token != null) logout()
        store.baseUrl = normalized
        // A different server means a different account namespace.
        store.forgetVault()
        api = null
        refreshProviders()
        return true
    }

    suspend fun login(email: String, password: String) {
        val trimmed = email.trim()
        val validation = validateCredentials(trimmed, password, registering = false)
        if (validation != null) {
            fail(validation)
            return
        }
        runAuth { client -> client.login(trimmed, password, deviceName()) }
    }

    suspend fun register(email: String, password: String) {
        val trimmed = email.trim()
        val validation = validateCredentials(trimmed, password, registering = true)
        if (validation != null) {
            fail(validation)
            return
        }
        runAuth { client -> client.register(trimmed, password, deviceName()) }
    }

    private fun validateCredentials(email: String, password: String, registering: Boolean): String? {
        if (!Regex(EMAIL_PATTERN).matches(email)) return "Email không hợp lệ."
        if (password.length < 8) return "Mật khẩu tài khoản phải có ít nhất 8 ký tự."
        if (registering && password.isBlank()) return "Mật khẩu không được để trống."
        return null
    }

    private suspend fun runAuth(block: suspend (SyncApiClient) -> AuthResult) {
        val client = ensureApi()
        _busy.value = true
        val previous = _state.value
        try {
            val result = block(client)
            onAuthenticated(client, result)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            _state.value = AccountState.Error(authErrorMessage(t), previous)
        } finally {
            _busy.value = false
        }
    }

    private suspend fun refreshPlan(client: SyncApiClient) {
        val plan = runCatching { withContext(Dispatchers.IO) { client.plan() } }.getOrNull()
        _plan.value = plan
    }

    private suspend fun onAuthenticated(client: SyncApiClient, result: AuthResult) {
        val previousOwner = store.vaultOwnerId
        if (previousOwner != null && previousOwner != result.user.id) {
            // Another account's vault state must never leak into this session.
            store.forgetVault()
        }
        currentUser = result.user
        passphrase = null
        vaultKey = null
        vaultSalt = null
        cachedVault = null
        store.saveSession(result.token, result.user)
        store.vaultOwnerId = result.user.id
        api = client

        val remote = runCatching { withContext(Dispatchers.IO) { client.state() } }.getOrNull()
        if (remote != null) {
            val salt = remote.vaultSalt
            store.setVaultMeta(salt, remote.revision)
            _state.value = if (salt.isNullOrBlank()) {
                AccountState.NeedsVault(result.user)
            } else {
                AccountState.NeedsUnlock(result.user)
            }
        } else {
            _state.value = if (store.vaultSalt != null) {
                AccountState.NeedsUnlock(result.user)
            } else {
                AccountState.NeedsVault(result.user)
            }
        }
        loadProviders()
        refreshPlan(client)
    }

    /** Creates the vault key for this account. The first successful sync persists the salt. */
    suspend fun setupVault(newPassphrase: String, confirmation: String) {
        val user = currentUser ?: return
        if (newPassphrase.length < 8) {
            fail("Mật khẩu kho phải có ít nhất 8 ký tự.")
            return
        }
        if (newPassphrase != confirmation) {
            fail("Mật khẩu kho nhập lại không khớp.")
            return
        }
        val salt = vaultSalt
            ?: store.vaultSalt?.let(::decodeSaltOrNull)
            ?: VaultCrypto.generateSalt()
        val key = withContext(Dispatchers.Default) {
            VaultCrypto.deriveKey(newPassphrase, salt)
        }
        passphrase = newPassphrase
        vaultKey = key
        vaultSalt = salt
        cachedVault = CachedVault()
        _state.value = AccountState.Unlocked(
            user = user,
            revision = store.revision,
            lastSyncAt = store.lastSyncAt,
            message = "Kho đã sẵn sàng. Nhấn “Đồng bộ ngay” để tạo bản sao đầu tiên.",
        )
    }

    suspend fun unlock(candidate: String) {
        val user = currentUser ?: return
        if (candidate.isEmpty()) {
            fail("Nhập mật khẩu kho.")
            return
        }
        _busy.value = true
        try {
            val unlocked = withContext(Dispatchers.IO) { unlockInternal(user, candidate) }
            _state.value = unlocked
        } catch (e: CancellationException) {
            throw e
        } catch (e: WrongPassphraseException) {
            _state.value = AccountState.Error(
                "Sai mật khẩu kho. Không có chức năng đặt lại mật khẩu kho.",
                AccountState.NeedsUnlock(user, "Sai mật khẩu kho."),
            )
        } catch (t: Throwable) {
            _state.value = AccountState.Error(
                syncErrorMessage(t),
                AccountState.NeedsUnlock(user),
            )
        } finally {
            _busy.value = false
        }
    }

    private suspend fun unlockInternal(user: SyncUser, candidate: String): AccountState.Unlocked {
        val client = api ?: ensureApi()
        val saltText = store.vaultSalt
            ?: runCatching { client.state().vaultSalt }.getOrNull()
            ?: throw IllegalStateException("Tài khoản chưa thiết lập kho mã hoá.")
        val salt = decodeSalt(saltText)
        val key = VaultCrypto.deriveKey(candidate, salt)

        var remoteRevision = 0L
        var remoteManifest: VaultManifest? = null
        var networkError: IOException? = null
        try {
            val bytes = client.getManifest()
            if (bytes.isNotEmpty()) {
                remoteManifest = VaultCrypto.decryptManifest(bytes, key)
                remoteRevision = runCatching { client.state().revision }.getOrDefault(store.revision)
            }
        } catch (e: WrongPassphraseException) {
            throw e
        } catch (e: IOException) {
            networkError = e
        }

        // A stale local cache may be encrypted with an older salt. The remote manifest
        // is authoritative, so a cache authentication failure is only fatal offline.
        val cached = try {
            store.readManifestCache(key)
        } catch (e: Exception) {
            if (remoteManifest == null) throw e
            null
        }

        if (remoteManifest == null && cached == null && networkError != null) {
            throw networkError
        }

        val effective = when {
            remoteManifest != null -> CachedVault(
                revision = remoteRevision,
                manifest = remoteManifest,
                objectStates = cached?.objectStates.orEmpty(),
                remoteOnly = cached?.remoteOnly.orEmpty(),
            )

            cached != null -> cached
            else -> CachedVault(revision = remoteRevision)
        }

        passphrase = candidate
        vaultKey = key
        vaultSalt = salt
        cachedVault = effective
        store.setVaultMeta(saltText, effective.revision)

        val remoteState: SyncState? = runCatching { client.state() }.getOrNull()
        if (remoteState?.vaultSalt != null) {
            store.setVaultMeta(remoteState.vaultSalt, effective.revision)
        }
        val lastSyncAt = store.lastSyncAt.takeIf { it > 0 }
            ?: remoteState?.updatedAt?.takeIf { it > 0 }
            ?: 0
        if (lastSyncAt > 0) store.lastSyncAt = lastSyncAt
        return AccountState.Unlocked(
            user = user,
            revision = effective.revision,
            quotaBytes = remoteState?.quotaBytes ?: 0,
            usedBytes = remoteState?.usedBytes ?: 0,
            lastSyncAt = lastSyncAt,
        )
    }

    fun logout() {
        if (!initialized) return
        store.clearSession()
        api?.token = null
        api = null
        currentUser = null
        passphrase = null
        vaultKey = null
        vaultSalt = null
        cachedVault = null
        _plan.value = null
        _state.value = AccountState.SignedOut
    }

    fun dismissError() {
        val current = _state.value as? AccountState.Error ?: return
        _state.value = current.previous ?: AccountState.SignedOut
    }

    // ---------------------------------------------------------------- OAuth

    fun startOAuth(context: Context, provider: ProviderInfo) {
        if (provider.id.isBlank() || provider.authorizationEndpoint.isBlank()) {
            fail("Nhà cung cấp đăng nhập không hợp lệ.")
            return
        }
        val redirect = provider.redirectUris.firstOrNull { it.equals(Pkce.REDIRECT_URI, ignoreCase = true) }
            ?: provider.redirectUris.firstOrNull { it.startsWith("delifyfiles://") }
            ?: Pkce.REDIRECT_URI
        if (providerRequiresRelay(provider.id)) {
            startRelayOAuth(context, provider, redirect)
            return
        }
        val verifier = Pkce.verifier()
        val state = Pkce.state()
        val url = try {
            Pkce.authorizationUrl(provider, redirect, Pkce.challenge(verifier), state)
        } catch (t: Throwable) {
            fail("Không tạo được liên kết đăng nhập: ${humanizeError(t)}")
            return
        }
        store.savePendingOAuth(
            PendingOAuth(provider.id, verifier, state, redirect, System.currentTimeMillis()),
        )
        openBrowser(context, url)
    }

    /**
     * Providers such as Google reject `delifyfiles://` redirect URIs, so the server owns
     * the HTTPS callback and hands the app a one-time code. The vault passphrase is not
     * involved: signing in still leaves the vault locked until it is entered.
     */
    private fun startRelayOAuth(context: Context, provider: ProviderInfo, redirect: String) {
        scope.launch {
            _busy.value = true
            val previous = _state.value
            try {
                val client = ensureApi()
                val start = withContext(Dispatchers.IO) {
                    client.startRelayOAuth(
                        provider = provider.id,
                        appRedirect = redirect,
                        deviceName = deviceName(),
                    )
                }
                if (start.url.isBlank()) {
                    _state.value = AccountState.Error("Máy chủ không trả về liên kết đăng nhập.", previous)
                    return@launch
                }
                store.savePendingOAuth(
                    PendingOAuth(
                        provider = provider.id,
                        verifier = "",
                        state = start.state,
                        redirectUri = redirect,
                        createdAt = System.currentTimeMillis(),
                        viaRelay = true,
                    ),
                )
                openBrowser(context, start.url)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _state.value = AccountState.Error(authErrorMessage(t), previous)
            } finally {
                _busy.value = false
            }
        }
    }

    private fun openBrowser(context: Context, url: String) {
        try {
            CustomTabsIntent.Builder()
                .setShowTitle(true)
                .build()
                .launchUrl(context, Uri.parse(url))
        } catch (t: Throwable) {
            store.clearPendingOAuth()
            fail("Không mở được trình duyệt: ${humanizeError(t)}")
        }
    }

    private fun providerRequiresRelay(id: String): Boolean = id.equals("google", ignoreCase = true)

    /** Called by [MainActivity] for `delifyfiles://auth/callback?...` intents. */
    fun handleOAuthRedirect(uri: Uri) {
        if (!initialized) return
        if (uri.scheme != "delifyfiles" || uri.host != "auth") return
        scope.launch {
            _busy.value = true
            val previous = _state.value
            try {
                completeOAuth(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _state.value = AccountState.Error(authErrorMessage(t), previous)
            } finally {
                _busy.value = false
            }
        }
    }

    private suspend fun completeOAuth(uri: Uri) {
        val pending = store.readPendingOAuth()
        if (pending == null) {
            fail("Phiên đăng nhập đã hết hạn. Hãy thử lại.")
            return
        }
        if (System.currentTimeMillis() - pending.createdAt > OAUTH_STATE_TTL_MS) {
            store.clearPendingOAuth()
            fail("Phiên đăng nhập đã hết hạn. Hãy thử lại.")
            return
        }
        val returnedState = uri.getQueryParameter("state")
        if (returnedState == null || returnedState != pending.state) {
            store.clearPendingOAuth()
            fail("Phản hồi đăng nhập không hợp lệ (state không khớp).")
            return
        }
        val error = uri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            store.clearPendingOAuth()
            val description = uri.getQueryParameter("error_description")
            fail("Đăng nhập bị huỷ: ${description?.takeIf { it.isNotBlank() } ?: error}")
            return
        }
        val code = uri.getQueryParameter("code")?.takeIf { it.isNotBlank() }
        if (code == null) {
            store.clearPendingOAuth()
            fail("Phản hồi đăng nhập không có mã uỷ quyền.")
            return
        }
        store.clearPendingOAuth()
        val client = ensureApi()
        val result = withContext(Dispatchers.IO) {
            if (pending.viaRelay) {
                client.redeemRelay(code)
            } else {
                client.oauth(
                    provider = pending.provider,
                    code = code,
                    codeVerifier = pending.verifier,
                    redirectUri = pending.redirectUri,
                    deviceName = deviceName(),
                )
            }
        }
        onAuthenticated(client, result)
    }

    // ---------------------------------------------------------------- Sync

    fun syncNow() {
        if (!initialized) return
        val active = _state.value as? AccountState.Unlocked ?: return
        scope.launch {
            val locked = syncMutex.tryLock()
            if (!locked) return@launch
            try {
                val candidate = passphrase
                val user = currentUser
                val client = api
                if (candidate == null || user == null || client == null) {
                    _state.value = AccountState.Error("Chưa mở khoá tài khoản.", active)
                    return@launch
                }
                val result = withContext(Dispatchers.IO) {
                    performSync(client, user, candidate)
                }
                _state.value = result
            } catch (e: CancellationException) {
                throw e
            } catch (e: WrongPassphraseException) {
                _state.value = AccountState.Error(
                    "Sai mật khẩu kho hoặc kho đã được tạo bằng mật khẩu khác.",
                    active,
                )
            } catch (t: Throwable) {
                _state.value = AccountState.Error(syncErrorMessage(t), active)
            } finally {
                syncMutex.unlock()
            }
        }
    }

    private suspend fun performSync(
        client: SyncApiClient,
        user: SyncUser,
        pass: String,
    ): AccountState.Unlocked {
        _state.value = AccountState.Syncing(user, "Đang kiểm tra tài khoản…")
        val now = System.currentTimeMillis()
        val stateBefore = client.state()
        var salt = decodeSaltOrNull(stateBefore.vaultSalt)
            ?: vaultSalt
            ?: store.vaultSalt?.let(::decodeSaltOrNull)
            ?: VaultCrypto.generateSalt()
        var key = VaultCrypto.deriveKey(pass, salt)

        // A wrong passphrase must fail before any ciphertext is uploaded.
        if (!stateBefore.vaultSalt.isNullOrBlank()) {
            val probe = client.getManifest()
            if (probe.isNotEmpty()) {
                VaultCrypto.decryptManifest(probe, key)
            }
        }

        var cached = cachedVault
            ?: runCatching { store.readManifestCache(key) }.getOrNull()
            ?: CachedVault()
        val previous = cached.manifest
        val previousById = previous.nodes.associateBy { it.id }

        val folders = LibraryStore.folders.value
        val rawItems = LibraryStore.items.value
        val preserveIds = HashSet<String>()
        val items = rawItems.map { item ->
            if (item.source == LibrarySource.DEVICE) {
                val file = item.localPath?.let { File(it) }
                if (file == null || !file.isFile) {
                    preserveIds += item.id
                    item
                } else {
                    item.copy(
                        size = file.length(),
                        lastModified = file.lastModified().takeIf { it > 0 } ?: item.lastModified,
                    )
                }
            } else {
                item
            }
        }

        val objectStates = cached.objectStates.toMutableMap()
        val remoteOnly = cached.remoteOnly.toMutableSet()
        val localIds = folders.mapTo(HashSet()) { it.id }.apply { items.mapTo(this) { it.id } }
        remoteOnly.removeAll { it in localIds }

        val objectIds = HashMap<String, String>()
        val uploads = ArrayList<LibraryItem>()
        for (item in items) {
            if (item.source != LibrarySource.DEVICE || item.id in preserveIds) continue
            val file = item.localPath?.let { File(it) } ?: continue
            val saved = objectStates[item.id]
            val previousNode = previousById[item.id]
            if (saved != null &&
                previousNode?.objectId == saved.objectId &&
                saved.size == file.length() &&
                saved.mtime == file.lastModified()
            ) {
                objectIds[item.id] = saved.objectId
            } else {
                uploads += item
            }
        }

        val probe = VaultMapping.buildLocalManifest(
            folders = folders,
            items = items,
            previous = previous,
            objectIds = objectIds,
            remoteOnly = remoteOnly,
            preserveIds = preserveIds,
            now = now,
        )
        val firstPush = stateBefore.vaultSalt.isNullOrBlank()
        val remoteUnchanged = cached.revision > 0 && stateBefore.revision == cached.revision
        val localUnchanged = uploads.isEmpty() &&
            preserveIds.isEmpty() &&
            VaultMapping.manifestsEqual(probe, previous)
        if (!firstPush && remoteUnchanged && localUnchanged) {
            val timestamp = System.currentTimeMillis()
            store.lastSyncAt = timestamp
            store.revision = cached.revision
            return AccountState.Unlocked(
                user = user,
                revision = cached.revision,
                quotaBytes = stateBefore.quotaBytes,
                usedBytes = stateBefore.usedBytes,
                lastSyncAt = timestamp,
                message = "Không có thay đổi cần đồng bộ.",
            )
        }

        for ((index, item) in uploads.withIndex()) {
            val file = File(item.localPath!!)
            val label = "Mã hoá ${item.name} (${index + 1}/${uploads.size})"
            _state.value = AccountState.Syncing(user, label, 0, file.length())
            val temp = File(appContext.cacheDir, "sync_${UUID.randomUUID()}.enc")
            try {
                val encrypted = EncFile.encryptFile(file, pass, temp) { done ->
                    _state.value = AccountState.Syncing(user, label, done, file.length())
                }
                _state.value = AccountState.Syncing(
                    user,
                    "Tải lên ${item.name} (${index + 1}/${uploads.size})",
                    0,
                    encrypted.encryptedSize,
                )
                val objectId = try {
                    client.putObject(encrypted.file.readBytes())
                } catch (e: SyncHttpException) {
                    if (e.status == 409) encrypted.sha256Hex else throw e
                }
                objectStates[item.id] = LocalObjectRef(
                    objectId = objectId,
                    size = file.length(),
                    mtime = file.lastModified(),
                )
                objectIds[item.id] = objectId
            } finally {
                temp.delete()
            }
        }

        val localManifest = VaultMapping.buildLocalManifest(
            folders = folders,
            items = items,
            previous = previous,
            objectIds = objectIds,
            remoteOnly = remoteOnly,
            preserveIds = preserveIds,
            now = System.currentTimeMillis(),
        )

        _state.value = AccountState.Syncing(user, "Đang hợp nhất danh mục…")
        val result = SyncEngine(client, VaultCrypto, pass).sync(localManifest)
        val merged = result.manifest

        val downloaded = HashMap<String, String>()
        val deviceNodes = merged.nodes.filter {
            it.deletedAt == null &&
                it.kind == VaultNode.KIND_FILE &&
                it.storage == VaultMapping.STORAGE_DEVICE &&
                it.objectId != null
        }
        for ((index, node) in deviceNodes.withIndex()) {
            val objectId = node.objectId ?: continue
            val existing = LibraryStore.item(node.id)
            val existingFile = existing?.localPath?.let { File(it) }
            val saved = objectStates[node.id]
            if (existingFile != null &&
                existingFile.isFile &&
                saved != null &&
                saved.objectId == objectId &&
                saved.size == existingFile.length()
            ) {
                downloaded[node.id] = existingFile.absolutePath
                continue
            }
            _state.value = AccountState.Syncing(
                user,
                "Tải xuống ${node.name} (${index + 1}/${deviceNodes.size})",
            )
            val bytes = client.getObject(objectId)
            val destination = downloadDestination(node, existing)
            decryptObjectToFile(bytes, pass, destination)
            objectStates[node.id] = LocalObjectRef(
                objectId = objectId,
                size = destination.length(),
                mtime = destination.lastModified(),
            )
            downloaded[node.id] = destination.absolutePath
        }

        applyMergedManifest(merged, downloaded, remoteOnly, objectStates)

        val finalState = runCatching { withContext(Dispatchers.IO) { client.state() } }.getOrNull()
        val timestamp = System.currentTimeMillis()
        val finalSaltText = finalState?.vaultSalt?.takeIf { it.isNotBlank() }
            ?: Base64.getEncoder().encodeToString(salt)
        vaultSalt = decodeSalt(finalSaltText)
        key = VaultCrypto.deriveKey(pass, vaultSalt!!)
        vaultKey = key

        val liveIds = merged.nodes.filter { it.deletedAt == null }.mapTo(HashSet()) { it.id }
        val prunedStates = objectStates.filterKeys { it in liveIds }
        val cache = CachedVault(
            revision = result.revision,
            manifest = merged,
            objectStates = prunedStates,
            remoteOnly = remoteOnly,
        )
        val cacheSaved = runCatching { store.writeManifestCache(cache, key) }.isSuccess
        store.setVaultMeta(finalSaltText, result.revision)
        refreshPlan(client)
        store.lastSyncAt = timestamp
        cachedVault = cache

        val message = when {
            !cacheSaved -> "Đã đồng bộ, nhưng không ghi được bộ nhớ đệm cục bộ."
            localUnchanged -> "Đã nhận thay đổi từ máy chủ."
            else -> "Đồng bộ hoàn tất."
        }
        return AccountState.Unlocked(
            user = user,
            revision = result.revision,
            quotaBytes = finalState?.quotaBytes ?: stateBefore.quotaBytes,
            usedBytes = finalState?.usedBytes ?: stateBefore.usedBytes,
            lastSyncAt = timestamp,
            message = message,
        )
    }

    private fun applyMergedManifest(
        manifest: VaultManifest,
        downloaded: Map<String, String>,
        remoteOnly: MutableSet<String>,
        objectStates: MutableMap<String, LocalObjectRef>,
    ) {
        val liveNodes = manifest.nodes.filter { it.deletedAt == null }

        for (node in liveNodes.filter { it.kind == VaultNode.KIND_FOLDER }) {
            if (node.id == LibraryStore.ROOT_ID) continue
            val existing = LibraryStore.folder(node.id)
            val parent = node.parentId
                ?.takeIf { it.isNotBlank() && LibraryStore.folder(it) != null }
                ?: LibraryStore.ROOT_ID
            LibraryStore.upsertFolder(
                LibraryFolder(
                    id = node.id,
                    name = node.name.ifBlank { "Thư mục" },
                    parentId = parent,
                    createdAt = node.createdAt.takeIf { it > 0 }
                        ?: existing?.createdAt
                        ?: System.currentTimeMillis(),
                ),
            )
        }

        for (node in liveNodes.filter { it.kind == VaultNode.KIND_FILE }) {
            val existing = LibraryStore.item(node.id)
            val source = VaultMapping.sourceFor(node.storage)
            if (node.storage == VaultMapping.STORAGE_DEVICE) {
                val path = downloaded[node.id] ?: existing?.localPath
                if (path == null) continue
                val base = existing ?: LibraryItem(
                    id = node.id,
                    folderId = node.parentId ?: LibraryStore.ROOT_ID,
                    name = node.name,
                    source = LibrarySource.DEVICE,
                    addedAt = node.createdAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
                )
                LibraryStore.upsertItem(
                    base.copy(
                        folderId = node.parentId ?: LibraryStore.ROOT_ID,
                        name = node.name,
                        size = node.size,
                        mime = node.mime ?: mimeTypeFor(node.name),
                        localPath = path,
                        lastModified = node.updatedAt,
                        encrypted = true,
                    ),
                )
                remoteOnly.remove(node.id)
            } else if (existing != null) {
                // Remote metadata is refreshed in place; connection id and remote key
                // are device-local and are deliberately not part of the manifest.
                LibraryStore.upsertItem(
                    existing.copy(
                        folderId = node.parentId ?: LibraryStore.ROOT_ID,
                        name = node.name,
                        size = node.size,
                        mime = node.mime ?: existing.mime,
                        encrypted = node.encrypted || existing.encrypted,
                        lastModified = maxOf(existing.lastModified, node.updatedAt),
                    ),
                )
                remoteOnly.remove(node.id)
            } else {
                // The vault knows about this item, but this device has no connection
                // for it. Keep it in the manifest without creating a dead entry.
                remoteOnly.add(node.id)
                if (source == null) remoteOnly.remove(node.id)
            }
        }

        for (node in manifest.nodes.filter { it.deletedAt != null }) {
            if (node.kind == VaultNode.KIND_FOLDER) {
                if (node.id != LibraryStore.ROOT_ID) LibraryStore.deleteFolderRecursive(node.id)
            } else {
                LibraryStore.removeItems(setOf(node.id))
            }
            remoteOnly.remove(node.id)
            objectStates.remove(node.id)
        }
    }

    private fun downloadDestination(node: VaultNode, existing: LibraryItem?): File {
        val libraryDir = LibraryStore.dir()
        val current = existing?.localPath?.let { File(it) }
        if (current != null && current.parentFile?.absolutePath == libraryDir.absolutePath) {
            return current
        }
        val name = safeName(node.name.ifBlank { node.id })
        return File(libraryDir, "${node.id}_$name")
    }

    private fun decryptObjectToFile(ciphertext: ByteArray, pass: String, destination: File) {
        try {
            val header = EncFile.parseHeader(ciphertext, ciphertext.size.toLong())
            val secret = EncFile.deriveKey(pass, header.salt)
            destination.parentFile?.mkdirs()
            val temp = File(destination.parentFile, "${destination.name}.part")
            try {
                temp.outputStream().use { output ->
                    for (index in 0 until header.chunkCount()) {
                        val start = header.chunkCipherStart(index).toInt()
                        val length = header.chunkCipherLength(index).toInt()
                        val chunk = ciphertext.copyOfRange(start, start + length)
                        output.write(EncFile.decryptChunk(chunk, index, secret, header))
                    }
                }
                if (destination.exists()) destination.delete()
                if (!temp.renameTo(destination)) {
                    temp.copyTo(destination, overwrite = true)
                    temp.delete()
                }
            } finally {
                temp.delete()
            }
        } catch (e: GeneralSecurityException) {
            throw IOException("Không giải mã được tệp đồng bộ (sai mật khẩu kho).", e)
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun ensureApi(): SyncApiClient {
        val current = api
        if (current != null) return current
        return SyncApiClient(store.baseUrl).also { client ->
            store.token?.let { client.token = it }
            api = client
        }
    }

    private suspend fun loadProviders() {
        val client = api ?: SyncApiClient(store.baseUrl)
        _providerStatus.value = ProviderStatus(loading = true, reachable = _providerStatus.value.reachable)
        val loaded = try {
            withContext(Dispatchers.IO) { client.providers() }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            _providerStatus.value = ProviderStatus(loading = false, reachable = false, error = humanizeError(t))
            _providers.value = emptyList()
            return
        }
        _providers.value = loaded.filter { it.id.isNotBlank() && it.authorizationEndpoint.isNotBlank() }
        _providerStatus.value = ProviderStatus(loading = false, reachable = true)
    }

    private fun fail(message: String) {
        val previous = (_state.value as? AccountState.Error)?.previous ?: _state.value
        _state.value = AccountState.Error(message, previous)
    }

    private fun normalizeBaseUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = when {
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> "http://$trimmed"
        }
        val url = withScheme.toHttpUrlOrNull() ?: return null
        if (url.scheme != "http" && url.scheme != "https") return null
        if (url.host.isBlank()) return null
        return url.toString().trimEnd('/')
    }

    private fun decodeSalt(value: String): ByteArray {
        return try {
            Base64.getDecoder().decode(value)
        } catch (e: IllegalArgumentException) {
            try {
                Base64.getUrlDecoder().decode(value)
            } catch (urlError: IllegalArgumentException) {
                throw IllegalStateException("Máy chủ trả về vaultSalt không hợp lệ.", urlError)
            }
        }
    }

    private fun decodeSaltOrNull(value: String?): ByteArray? {
        if (value.isNullOrBlank()) return null
        return runCatching { decodeSalt(value) }.getOrNull()
    }

    private fun deviceName(): String {
        val parts = listOf(
            Build.MANUFACTURER.orEmpty().trim(),
            Build.MODEL.orEmpty().trim(),
        ).filter { it.isNotBlank() }
        return parts.joinToString(" ").ifBlank { "Android" }.take(200)
    }

    private fun authErrorMessage(t: Throwable): String = when {
        t is SyncHttpException && t.status == 401 -> "Email hoặc mật khẩu không đúng."
        t is SyncHttpException && t.status == 409 -> "Email này đã được đăng ký."
        t is SyncHttpException && t.status == 400 ->
            "Thông tin không hợp lệ: ${t.message}"
        t is SyncHttpException -> "Máy chủ từ chối yêu cầu (${t.status}): ${t.message}"
        t is IOException -> "Không kết nối được máy chủ. Kiểm tra địa chỉ và mạng."
        t is JSONException -> "Phản hồi máy chủ không hợp lệ."
        else -> humanizeError(t)
    }

    private fun syncErrorMessage(t: Throwable): String = when {
        t is WrongPassphraseException -> "Sai mật khẩu kho hoặc kho được tạo bằng mật khẩu khác."
        t is SyncHttpException && t.status == 401 ->
            "Phiên đăng nhập đã hết hạn. Hãy đăng xuất và đăng nhập lại."
        t is SyncHttpException && t.status == 413 -> "Dung lượng lưu trữ trên máy chủ đã đầy."
        t is SyncHttpException && t.status == 409 ->
            "Xung đột phiên bản kho. Hãy thử đồng bộ lại."
        t is SyncHttpException -> "Máy chủ trả lỗi ${t.status}: ${t.message}"
        t is IOException -> "Mất kết nối khi đồng bộ: ${humanizeError(t)}"
        t is IllegalStateException -> humanizeError(t)
        else -> "Đồng bộ thất bại: ${humanizeError(t)}"
    }
}
