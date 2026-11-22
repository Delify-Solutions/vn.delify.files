package vn.delify.files.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Plaintext vault manifest. The whole structure is serialized to JSON and encrypted
 * before it leaves the device; the server only ever stores the resulting bytes.
 */
@Serializable
data class VaultManifest(
    val version: Int = VaultCrypto.MANIFEST_VERSION,
    val updatedAt: Long = 0,
    val nodes: List<VaultNode> = emptyList(),
)

/** A single file or folder in the vault tree. Deleted entries stay as tombstones. */
@Serializable
data class VaultNode(
    val id: String,
    val parentId: String? = null,
    val name: String,
    val kind: String,
    val size: Long = 0,
    val mime: String? = null,
    val objectId: String? = null,
    val storage: String = "sync",
    val encrypted: Boolean = true,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val deletedAt: Long? = null,
) {
    val isFolder: Boolean get() = kind == KIND_FOLDER
    val isTombstone: Boolean get() = deletedAt != null

    companion object {
        const val KIND_FOLDER = "folder"
        const val KIND_FILE = "file"
    }
}

/** Thrown when manifest authentication fails, i.e. the vault passphrase is wrong. */
class WrongPassphraseException(
    message: String = "Vault passphrase is incorrect",
    cause: Throwable? = null,
) : GeneralSecurityException(message, cause)

/**
 * Client-side vault cryptography.
 *
 * - Vault key: `PBKDF2-HMAC-SHA256(passphrase, vaultSalt, 210_000, 256 bits)`.
 * - Manifest: `nonce (12 bytes) || AES-256-GCM(ciphertext + 16-byte tag)`.
 *
 * The salt is not secret; it is stored in the account metadata and returned by
 * `GET /sync/state`. It must never be persisted without the user's passphrase being
 * available, because there is no server-side recovery.
 */
object VaultCrypto {
    private val random = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }

    /** Derives the 256-bit AES key used to protect the manifest. */
    fun deriveKey(
        passphrase: String,
        salt: ByteArray,
        iterations: Int = DEFAULT_ITERATIONS,
    ): SecretKey {
        require(salt.isNotEmpty()) { "vault salt must not be empty" }
        require(iterations > 0) { "iterations must be positive" }
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(KEY_ALGORITHM)
            val raw = factory.generateSecret(spec).encoded
            SecretKeySpec(raw, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    /** Random salt used when an account has no vault salt yet. */
    fun generateSalt(size: Int = SALT_SIZE): ByteArray =
        ByteArray(size).also { random.nextBytes(it) }

    /** Encrypts [manifest] with [key] and returns `nonce || ciphertext || tag`. */
    fun encryptManifest(manifest: VaultManifest, key: SecretKey): ByteArray {
        val plaintext = json.encodeToString(VaultManifest.serializer(), manifest).toByteArray(Charsets.UTF_8)
        return encrypt(plaintext, key)
    }

    /** Authenticates and decrypts a manifest produced by [encryptManifest]. */
    fun decryptManifest(ciphertext: ByteArray, key: SecretKey): VaultManifest {
        val plaintext = decrypt(ciphertext, key)
        return json.decodeFromString(VaultManifest.serializer(), plaintext.toString(Charsets.UTF_8))
    }

    /** Convenience overload for callers that keep the passphrase and salt around. */
    fun encryptManifest(manifest: VaultManifest, passphrase: String, salt: ByteArray): ByteArray =
        encryptManifest(manifest, deriveKey(passphrase, salt))

    /**
     * Convenience overload. Throws [WrongPassphraseException] when the passphrase does
     * not authenticate the manifest.
     */
    fun decryptManifest(ciphertext: ByteArray, passphrase: String, salt: ByteArray): VaultManifest =
        decryptManifest(ciphertext, deriveKey(passphrase, salt))

    /** Raw AES-256-GCM encryption with a fresh random nonce. */
    fun encrypt(plaintext: ByteArray, key: SecretKey): ByteArray {
        val nonce = ByteArray(NONCE_SIZE).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        val body = cipher.doFinal(plaintext)
        return nonce + body
    }

    /**
     * Raw AES-256-GCM decryption. Authentication failures are reported as
     * [WrongPassphraseException] because a wrong key is the only realistic cause.
     */
    fun decrypt(ciphertext: ByteArray, key: SecretKey): ByteArray {
        if (ciphertext.size < NONCE_SIZE + TAG_BYTES) {
            throw WrongPassphraseException("Encrypted vault manifest is truncated")
        }
        val nonce = ciphertext.copyOfRange(0, NONCE_SIZE)
        val body = ciphertext.copyOfRange(NONCE_SIZE, ciphertext.size)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            cipher.doFinal(body)
        } catch (e: AEADBadTagException) {
            throw WrongPassphraseException(cause = e)
        } catch (e: GeneralSecurityException) {
            throw WrongPassphraseException(cause = e)
        }
    }

    const val DEFAULT_ITERATIONS = 210_000
    const val SALT_SIZE = 16
    const val KEY_BITS = 256
    const val NONCE_SIZE = 12
    const val TAG_BITS = 128
    const val TAG_BYTES = TAG_BITS / 8
    const val MANIFEST_VERSION = 1

    private const val KEY_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
}
