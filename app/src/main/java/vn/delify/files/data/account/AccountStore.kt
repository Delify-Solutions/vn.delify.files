package vn.delify.files.data.account

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import vn.delify.files.sync.SyncApiClient
import vn.delify.files.sync.SyncUser
import vn.delify.files.sync.VaultCrypto
import vn.delify.files.sync.VaultManifest
import java.io.File
import java.util.UUID
import javax.crypto.SecretKey

/** Locally cached encrypted vault, kept encrypted with the vault key. */
data class CachedVault(
    val revision: Long = 0,
    val manifest: VaultManifest = VaultManifest(),
    val objectStates: Map<String, LocalObjectRef> = emptyMap(),
    val remoteOnly: Set<String> = emptySet(),
)

/** OAuth request that is waiting for the browser callback. */
data class PendingOAuth(
    val provider: String,
    val verifier: String,
    val state: String,
    val redirectUri: String,
    val createdAt: Long,
    /** True when the server relay performs the provider exchange (e.g. Google). */
    val viaRelay: Boolean = false,
)

/**
 * Account persistence.
 *
 * The JWT and public account metadata live in app-private SharedPreferences. The vault
 * passphrase and derived key are never written here: the only persisted vault data is
 * [CachedVault], encrypted with the key derived from the passphrase.
 */
class AccountStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val accountDir = File(appContext.filesDir, "account").apply { mkdirs() }
    private val cacheFile = File(accountDir, "vault.enc")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }

    var baseUrl: String
        get() = prefs.getString(KEY_BASE_URL, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_BASE_URL
        set(value) {
            prefs.edit().putString(KEY_BASE_URL, value.trim().trimEnd('/')).apply()
        }

    val token: String? get() = prefs.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() }

    var vaultSalt: String?
        get() = prefs.getString(KEY_VAULT_SALT, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_VAULT_SALT) else putString(KEY_VAULT_SALT, value)
            }.apply()
        }

    var revision: Long
        get() = prefs.getLong(KEY_REVISION, 0)
        set(value) {
            prefs.edit().putLong(KEY_REVISION, value).apply()
        }

    var lastSyncAt: Long
        get() = prefs.getLong(KEY_LAST_SYNC_AT, 0)
        set(value) {
            prefs.edit().putLong(KEY_LAST_SYNC_AT, value).apply()
        }

    /**
     * Account that owns the on-disk vault cache and vault metadata. Switched accounts must not
     * inherit the previous account's salt, revision or cached manifest.
     */
    var vaultOwnerId: String?
        get() = prefs.getString(KEY_VAULT_OWNER_ID, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_VAULT_OWNER_ID) else putString(KEY_VAULT_OWNER_ID, value)
            }.apply()
        }

    /** Stable per-install identifier sent as the device name fallback. */
    val deviceId: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_ID, null)
            if (!existing.isNullOrBlank()) return existing
            val created = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, created).apply()
            return created
        }

    fun savedUser(): SyncUser? {
        val email = prefs.getString(KEY_EMAIL, null)?.takeIf { it.isNotBlank() } ?: return null
        return SyncUser(
            id = prefs.getString(KEY_USER_ID, null).orEmpty(),
            email = email,
            displayName = prefs.getString(KEY_DISPLAY_NAME, null)?.takeIf { it.isNotBlank() },
        )
    }

    fun saveSession(token: String, user: SyncUser) {
        prefs.edit()
            .putString(KEY_TOKEN, token)
            .putString(KEY_USER_ID, user.id)
            .putString(KEY_EMAIL, user.email)
            .putString(KEY_DISPLAY_NAME, user.displayName.orEmpty())
            .apply()
    }

    fun clearSession() {
        prefs.edit()
            .remove(KEY_TOKEN)
            .remove(KEY_USER_ID)
            .remove(KEY_EMAIL)
            .remove(KEY_DISPLAY_NAME)
            .remove(KEY_VAULT_SALT)
            .remove(KEY_REVISION)
            .remove(KEY_LAST_SYNC_AT)
            .apply()
    }

    /** Drops all vault state belonging to the previous account: salt, revision, owner and cache. */
    fun forgetVault() {
        prefs.edit()
            .remove(KEY_VAULT_SALT)
            .remove(KEY_REVISION)
            .remove(KEY_LAST_SYNC_AT)
            .remove(KEY_VAULT_OWNER_ID)
            .apply()
        clearManifestCache()
    }

    fun setVaultMeta(salt: String?, revision: Long) {
        prefs.edit().apply {
            if (salt.isNullOrBlank()) remove(KEY_VAULT_SALT) else putString(KEY_VAULT_SALT, salt)
            putLong(KEY_REVISION, revision)
        }.apply()
    }

    fun savePendingOAuth(pending: PendingOAuth) {
        val body = JSONObject()
            .put("provider", pending.provider)
            .put("verifier", pending.verifier)
            .put("state", pending.state)
            .put("redirectUri", pending.redirectUri)
            .put("createdAt", pending.createdAt)
            .put("viaRelay", pending.viaRelay)
            .toString()
        prefs.edit().putString(KEY_PENDING_OAUTH, body).apply()
    }

    fun readPendingOAuth(): PendingOAuth? {
        val raw = prefs.getString(KEY_PENDING_OAUTH, null) ?: return null
        return runCatching {
            val body = JSONObject(raw)
            PendingOAuth(
                provider = body.optString("provider"),
                verifier = body.optString("verifier"),
                state = body.optString("state"),
                redirectUri = body.optString("redirectUri"),
                createdAt = body.optLong("createdAt"),
                viaRelay = body.optBoolean("viaRelay"),
            ).takeIf { it.provider.isNotBlank() && it.verifier.isNotBlank() && it.state.isNotBlank() }
        }.getOrNull()
    }

    fun clearPendingOAuth() {
        prefs.edit().remove(KEY_PENDING_OAUTH).apply()
    }

    fun readManifestCache(key: SecretKey): CachedVault? {
        if (!cacheFile.isFile) return null
        val plain = VaultCrypto.decrypt(cacheFile.readBytes(), key)
        val root = JSONObject(plain.toString(Charsets.UTF_8))
        val manifestJson = root.getString("manifest")
        val manifest = json.decodeFromString(VaultManifest.serializer(), manifestJson)
        val states = LinkedHashMap<String, LocalObjectRef>()
        root.optJSONObject("objects")?.let { objects ->
            val keys = objects.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val entry = objects.optJSONObject(id) ?: continue
                val objectId = entry.optString("objectId")
                if (objectId.isBlank()) continue
                states[id] = LocalObjectRef(
                    objectId = objectId,
                    size = entry.optLong("size"),
                    mtime = entry.optLong("mtime"),
                )
            }
        }
        val remoteOnly = LinkedHashSet<String>()
        root.optJSONArray("remoteOnly")?.let { array: JSONArray ->
            for (index in 0 until array.length()) {
                array.optString(index).takeIf { it.isNotBlank() }?.let(remoteOnly::add)
            }
        }
        return CachedVault(
            revision = root.optLong("revision"),
            manifest = manifest,
            objectStates = states,
            remoteOnly = remoteOnly,
        )
    }

    fun writeManifestCache(cached: CachedVault, key: SecretKey) {
        val objects = JSONObject()
        cached.objectStates.forEach { (id, ref) ->
            objects.put(
                id,
                JSONObject()
                    .put("objectId", ref.objectId)
                    .put("size", ref.size)
                    .put("mtime", ref.mtime),
            )
        }
        val root = JSONObject()
            .put("revision", cached.revision)
            .put("manifest", json.encodeToString(VaultManifest.serializer(), cached.manifest))
            .put("objects", objects)
            .put("remoteOnly", JSONArray(cached.remoteOnly.toList()))
        val ciphertext = VaultCrypto.encrypt(root.toString().toByteArray(Charsets.UTF_8), key)
        accountDir.mkdirs()
        val temp = File(accountDir, "vault.enc.tmp")
        temp.writeBytes(ciphertext)
        if (cacheFile.exists()) cacheFile.delete()
        if (!temp.renameTo(cacheFile)) {
            temp.copyTo(cacheFile, overwrite = true)
            temp.delete()
        }
    }

    fun clearManifestCache() {
        cacheFile.delete()
        File(accountDir, "vault.enc.tmp").delete()
    }

    companion object {
        /**
         * Production by default. The emulator URL is only a hint shown on the account
         * screen, never a silent default that would strand a real device.
         */
        const val DEFAULT_BASE_URL = SyncApiClient.DEFAULT_BASE_URL
        const val EMULATOR_BASE_URL = "http://10.0.2.2:8787"

        private const val PREFS_NAME = "account"
        private const val KEY_BASE_URL = "baseUrl"
        private const val KEY_TOKEN = "token"
        private const val KEY_USER_ID = "userId"
        private const val KEY_EMAIL = "email"
        private const val KEY_DISPLAY_NAME = "displayName"
        private const val KEY_DEVICE_ID = "deviceId"
        private const val KEY_VAULT_SALT = "vaultSalt"
        private const val KEY_REVISION = "revision"
        private const val KEY_LAST_SYNC_AT = "lastSyncAt"
        private const val KEY_VAULT_OWNER_ID = "vaultOwnerId"
        private const val KEY_PENDING_OAUTH = "pendingOAuth"
    }
}
