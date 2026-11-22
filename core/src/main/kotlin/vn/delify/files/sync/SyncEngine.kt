package vn.delify.files.sync

import java.util.Base64

/** Merged manifest and the server revision it was persisted as. */
data class SyncResult(val manifest: VaultManifest, val revision: Long)

/**
 * Orchestrates one vault sync: pull, decrypt, merge, upload blobs, push.
 *
 * Encryption never leaves the client: [SyncApiClient] only sees the ciphertext produced
 * by [VaultCrypto]. The passphrase is kept by the engine and is never sent to the server.
 *
 * ```kotlin
 * val http = SyncApiClient("https://sync.delify.vn")
 * val auth = http.login("user@example.com", "account-password", "MacBook")
 * val engine = SyncEngine(http, VaultCrypto, vaultPassphrase = "vault-passphrase")
 * val state = http.state()                       // revision + vaultSalt
 * val result = engine.sync(localManifest, pendingObjects)
 * println("pushed revision ${result.revision}")
 * ```
 *
 * [pendingObjects] maps object ids to ciphertext bytes. Keys are informational; the
 * content-addressed id the server validates is always `sha256(ciphertext)`.
 */
class SyncEngine(
    private val http: SyncApiClient,
    private val crypto: VaultCrypto,
    private val passphrase: String,
    private val maxConflictRetries: Int = DEFAULT_CONFLICT_RETRIES,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val merger = VaultMerger()

    init {
        require(maxConflictRetries >= 0) { "maxConflictRetries must not be negative" }
    }

    /**
     * Synchronizes [localManifest], uploading any [pendingObjects] first and then pushing
     * the merged encrypted manifest. A stale `If-Match` returns `409`; the engine pulls
     * the newer manifest, merges it again, and retries up to [maxConflictRetries] times.
     *
     * @throws WrongPassphraseException if the remote manifest cannot be authenticated.
     * @throws SyncHttpException on non-conflict HTTP failures, or when retries run out.
     */
    suspend fun sync(
        localManifest: VaultManifest,
        pendingObjects: Map<String, ByteArray> = emptyMap(),
    ): SyncResult {
        val state = http.state()
        val saltHeader = state.vaultSalt?.takeIf { it.isNotBlank() }
        val salt = saltHeader?.let(::decodeSalt) ?: crypto.generateSalt()
        val encodedSalt = saltHeader ?: Base64.getEncoder().encodeToString(salt)
        val key = crypto.deriveKey(passphrase, salt)

        var merged = localManifest
        var expectedRevision = state.revision
        val pulled = http.getManifest()
        if (pulled.isNotEmpty()) {
            merged = merger.merge(merged, crypto.decryptManifest(pulled, key))
        }
        expectedRevision = http.lastManifestRevision ?: expectedRevision

        uploadObjects(pendingObjects)

        var retries = 0
        while (true) {
            val toPush = merged.copy(
                updatedAt = maxOf(merged.updatedAt, localManifest.updatedAt, now()),
            )
            val ciphertext = crypto.encryptManifest(toPush, key)
            try {
                val revision = http.putManifest(ciphertext, expectedRevision, encodedSalt)
                return SyncResult(toPush, revision)
            } catch (e: SyncHttpException) {
                if (e.status != 409) throw e
                if (retries >= maxConflictRetries) throw e
                retries++

                val conflictRevision = e.revision ?: http.state().revision
                val remoteBytes = http.getManifest()
                if (remoteBytes.isNotEmpty()) {
                    merged = merger.merge(
                        merged,
                        crypto.decryptManifest(remoteBytes, key),
                    )
                }
                expectedRevision = http.lastManifestRevision ?: conflictRevision
            }
        }
    }

    private suspend fun uploadObjects(objects: Map<String, ByteArray>) {
        for (bytes in objects.values) {
            try {
                http.putObject(bytes)
            } catch (e: SyncHttpException) {
                // Objects are immutable and content-addressed; an id that already exists
                // is already the correct ciphertext and needs no further action.
                if (e.status != 409) throw e
            }
        }
    }

    private fun decodeSalt(value: String): ByteArray {
        return try {
            Base64.getDecoder().decode(value)
        } catch (e: IllegalArgumentException) {
            try {
                Base64.getUrlDecoder().decode(value)
            } catch (urlError: IllegalArgumentException) {
                throw IllegalStateException("Server returned an invalid vaultSalt", urlError)
            }
        }
    }

    companion object {
        const val DEFAULT_CONFLICT_RETRIES = 3
    }
}
