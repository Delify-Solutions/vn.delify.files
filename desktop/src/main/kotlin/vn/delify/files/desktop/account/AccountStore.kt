package vn.delify.files.desktop.account

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import vn.delify.files.desktop.AppPaths
import vn.delify.files.sync.SyncApiClient
import vn.delify.files.sync.SyncUser
import vn.delify.files.sync.VaultCrypto
import vn.delify.files.sync.VaultManifest
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import javax.crypto.SecretKey

/** Size/mtime of the plaintext file that produced a content-addressed object. */
data class LocalObjectRef(
    val objectId: String,
    val size: Long,
    val mtime: Long,
)

/** Decrypted local state kept on disk so an unchanged vault needs no network round trip. */
data class CachedVault(
    val revision: Long,
    val salt: String?,
    val manifest: VaultManifest,
    val refs: Map<String, LocalObjectRef> = emptyMap(),
    val remoteOnly: Set<String> = emptySet(),
)

/** Everything needed to restore an account without storing the passphrase. */
data class AccountSession(
    val baseUrl: String = SyncApiClient.DEFAULT_BASE_URL,
    val token: String? = null,
    val user: SyncUser? = null,
    val vaultOwnerId: String? = null,
    val vaultSalt: String? = null,
    val revision: Long = 0,
    val vaultFolder: String = defaultVaultFolder().absolutePath,
    val lastSyncAt: Long = 0,
    val folderBaselinePending: Boolean = false,
)

internal fun defaultVaultFolder(): File = File(System.getProperty("user.home"), "DeFiles")

/**
 * Persists the session (JWT, account metadata, revision) and the encrypted local manifest.
 *
 * Secrets on disk: the JWT and the ciphertext of the local manifest. The vault passphrase is
 * never written. Both files are created atomically with `0600` permissions on POSIX systems.
 */
class AccountStore(val dir: File = AppPaths.configDir) {
    val sessionFile: File get() = File(dir, "account.json")
    val cacheFile: File get() = File(dir, "vault-cache.enc")

    fun loadSession(): AccountSession {
        if (!sessionFile.isFile) return AccountSession()
        return try {
            AccountStoreJson.decodeSession(sessionFile.readText(Charsets.UTF_8))
        } catch (t: Throwable) {
            // Never echo the file content: it contains the bearer token.
            System.err.println("DeFiles: cannot read account.json (${t.javaClass.simpleName})")
            AccountSession()
        }
    }

    fun saveSession(session: AccountSession) {
        SecureFiles.write(sessionFile, AccountStoreJson.encodeSession(session).toByteArray(Charsets.UTF_8))
    }

    /** Clears the token/user while preserving the vault revision, salt and folder. */
    fun clearSession(session: AccountSession): AccountSession {
        val cleared = session.copy(token = null, user = null)
        saveSession(cleared)
        return cleared
    }

    /** Salt stored in the cache header; readable without the passphrase because it is not secret. */
    fun cacheSalt(): ByteArray? = try {
        if (!cacheFile.isFile) null else CacheFile.readSalt(cacheFile.readBytes())
    } catch (t: Throwable) {
        null
    }

    fun readCache(key: SecretKey): CachedVault? {
        if (!cacheFile.isFile) return null
        val file = CacheFile.parse(cacheFile.readBytes())
        val plaintext = VaultCrypto.decrypt(file.ciphertext, key)
        return AccountStoreJson.decodeCache(plaintext.toString(Charsets.UTF_8))
    }

    fun writeCache(cache: CachedVault, key: SecretKey) {
        val plaintext = AccountStoreJson.encodeCache(cache).toByteArray(Charsets.UTF_8)
        val ciphertext = VaultCrypto.encrypt(plaintext, key)
        SecureFiles.write(cacheFile, CacheFile.build(cache.salt, ciphertext))
    }

    fun deleteCache() {
        if (cacheFile.exists()) cacheFile.delete()
    }
}

private object SecureFiles {
    fun write(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw IOException("Không xác định được thư mục cấu hình")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Không tạo được thư mục ${parent.absolutePath}")
        }
        val temp = File.createTempFile("delify", ".tmp", parent)
        try {
            temp.writeBytes(bytes)
            try {
                Files.setPosixFilePermissions(
                    temp.toPath(),
                    setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                )
            } catch (_: UnsupportedOperationException) {
                // Windows: ACLs are inherited from the user profile directory.
            }
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}

private object CacheFile {
    private const val MAGIC = "ZFCACHE1"
    private const val VERSION = 1
    private const val HEADER = 10

    fun build(salt: String?, ciphertext: ByteArray): ByteArray {
        val saltBytes = salt?.toByteArray(Charsets.US_ASCII) ?: ByteArray(0)
        require(saltBytes.size <= 255) { "vault salt is too long" }
        val header = ByteArray(HEADER + saltBytes.size)
        MAGIC.toByteArray(Charsets.US_ASCII).copyInto(header, 0)
        header[8] = VERSION.toByte()
        header[9] = saltBytes.size.toByte()
        saltBytes.copyInto(header, HEADER)
        return header + ciphertext
    }

    fun readSalt(bytes: ByteArray): ByteArray? {
        if (bytes.size < HEADER) return null
        if (String(bytes, 0, 8, Charsets.US_ASCII) != MAGIC) return null
        val length = bytes[9].toInt() and 0xFF
        if (length == 0 || bytes.size < HEADER + length) return null
        return bytes.copyOfRange(HEADER, HEADER + length)
    }

    fun parse(bytes: ByteArray): Parsed {
        if (bytes.size < HEADER) throw IOException("Bộ nhớ đệm kho không hợp lệ")
        if (String(bytes, 0, 8, Charsets.US_ASCII) != MAGIC) {
            throw IOException("Bộ nhớ đệm kho không hợp lệ")
        }
        if ((bytes[8].toInt() and 0xFF) != VERSION) {
            throw IOException("Phiên bản bộ nhớ đệm kho không hỗ trợ")
        }
        val length = bytes[9].toInt() and 0xFF
        if (bytes.size < HEADER + length) throw IOException("Bộ nhớ đệm kho không hợp lệ")
        return Parsed(bytes.copyOfRange(HEADER + length, bytes.size))
    }

    class Parsed(val ciphertext: ByteArray)
}

private object AccountStoreJson {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }

    fun encodeSession(session: AccountSession): String = JSONObject().apply {
        put("version", 1)
        put("baseUrl", session.baseUrl)
        put("token", session.token ?: JSONObject.NULL)
        put("vaultOwnerId", session.vaultOwnerId ?: JSONObject.NULL)
        put("vaultSalt", session.vaultSalt ?: JSONObject.NULL)
        put("revision", session.revision)
        put("vaultFolder", session.vaultFolder)
        put("lastSyncAt", session.lastSyncAt)
        put("folderBaselinePending", session.folderBaselinePending)
        session.user?.let { user ->
            put(
                "user",
                JSONObject().apply {
                    put("id", user.id)
                    put("email", user.email)
                    put("displayName", user.displayName ?: JSONObject.NULL)
                    put("createdAt", user.createdAt)
                },
            )
        }
    }.toString(2)

    fun decodeSession(raw: String): AccountSession {
        if (raw.isBlank()) return AccountSession()
        val root = JSONObject(raw)
        val userObject = root.optJSONObject("user")
        val user = userObject?.let {
            SyncUser(
                id = it.optString("id"),
                email = it.optString("email"),
                displayName = it.optString("displayName").takeIf { value -> value.isNotBlank() },
                createdAt = it.optLong("createdAt", 0),
            )
        }
        val storedBaseUrl = root.optString("baseUrl", SyncApiClient.DEFAULT_BASE_URL)
            .ifBlank { SyncApiClient.DEFAULT_BASE_URL }
        // Builds before 0.6 stored the development server; shipped clients always talk
        // to production unless the user enters another host on the account screen.
        val baseUrl = if (storedBaseUrl == SyncApiClient.LOCAL_BASE_URL) {
            SyncApiClient.DEFAULT_BASE_URL
        } else {
            storedBaseUrl
        }
        return AccountSession(
            baseUrl = baseUrl,
            token = root.optString("token").takeIf { it.isNotBlank() },
            user = user,
            vaultOwnerId = root.optString("vaultOwnerId").takeIf { it.isNotBlank() },
            vaultSalt = root.optString("vaultSalt").takeIf { it.isNotBlank() },
            revision = root.optLong("revision", 0),
            vaultFolder = root.optString("vaultFolder").ifBlank {
                defaultVaultFolder().absolutePath
            },
            lastSyncAt = root.optLong("lastSyncAt", 0),
            folderBaselinePending = root.optBoolean("folderBaselinePending", false),
        )
    }

    fun encodeCache(cache: CachedVault): String = JSONObject().apply {
        put("version", 1)
        put("revision", cache.revision)
        put("salt", cache.salt ?: JSONObject.NULL)
        put("manifest", json.encodeToString(VaultManifest.serializer(), cache.manifest))
        put(
            "refs",
            JSONObject().apply {
                cache.refs.forEach { (id, ref) ->
                    put(
                        id,
                        JSONObject().apply {
                            put("objectId", ref.objectId)
                            put("size", ref.size)
                            put("mtime", ref.mtime)
                        },
                    )
                }
            },
        )
        put("remoteOnly", JSONArray(cache.remoteOnly.toList()))
    }.toString()

    fun decodeCache(raw: String): CachedVault {
        val root = JSONObject(raw)
        val manifest = json.decodeFromString(
            VaultManifest.serializer(),
            root.optString("manifest", "{}"),
        )
        val refsObject = root.optJSONObject("refs") ?: JSONObject()
        val refs = LinkedHashMap<String, LocalObjectRef>()
        refsObject.keys().forEach { id ->
            val value = refsObject.optJSONObject(id) ?: return@forEach
            val objectId = value.optString("objectId").takeIf { it.isNotBlank() } ?: return@forEach
            refs[id] = LocalObjectRef(
                objectId = objectId,
                size = value.optLong("size", 0),
                mtime = value.optLong("mtime", 0),
            )
        }
        val remoteArray = root.optJSONArray("remoteOnly") ?: JSONArray()
        val remoteOnly = LinkedHashSet<String>()
        for (index in 0 until remoteArray.length()) {
            remoteArray.optString(index).takeIf { it.isNotBlank() }?.let(remoteOnly::add)
        }
        return CachedVault(
            revision = root.optLong("revision", 0),
            salt = root.optString("salt").takeIf { it.isNotBlank() },
            manifest = manifest,
            refs = refs,
            remoteOnly = remoteOnly,
        )
    }
}
