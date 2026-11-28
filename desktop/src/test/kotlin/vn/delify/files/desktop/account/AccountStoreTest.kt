package vn.delify.files.desktop.account

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.delify.files.sync.SyncApiClient
import vn.delify.files.sync.SyncUser
import vn.delify.files.sync.VaultCrypto
import vn.delify.files.sync.VaultManifest
import vn.delify.files.sync.VaultNode
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.Base64

class AccountStoreTest {
    private val dir: File = kotlin.io.path.createTempDirectory("delify-account-store").toFile()
    private val store = AccountStore(dir)

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    private fun sampleSession() = AccountSession(
        baseUrl = "https://sync.example.com",
        token = "jwt-test-token",
        user = SyncUser(id = "u1", email = "login@example.com", displayName = "Delify", createdAt = 5),
        vaultOwnerId = "u1",
        vaultSalt = "c2FsdA==",
        revision = 7,
        vaultFolder = File(dir, "Vault").absolutePath,
        lastSyncAt = 123456789,
        folderBaselinePending = true,
    )

    @Test
    fun storedDevelopmentServerMigratesToProduction() {
        val legacy = sampleSession().copy(baseUrl = SyncApiClient.LOCAL_BASE_URL)
        store.saveSession(legacy)
        assertEquals(SyncApiClient.DEFAULT_BASE_URL, AccountStore(dir).loadSession().baseUrl)
    }

    @Test
    fun sessionRoundTripAndSecurePermissions() {
        store.saveSession(sampleSession())
        val loaded = AccountStore(dir).loadSession()
        assertEquals(sampleSession(), loaded)

        try {
            Files.getPosixFilePermissions(store.sessionFile.toPath())
        } catch (t: UnsupportedOperationException) {
            return
        }
        val permissions = Files.getPosixFilePermissions(store.sessionFile.toPath())
        assertTrue(permissions.contains(PosixFilePermission.OWNER_READ))
        assertTrue(permissions.contains(PosixFilePermission.OWNER_WRITE))
        assertFalse(permissions.contains(PosixFilePermission.GROUP_READ))
        assertFalse(permissions.contains(PosixFilePermission.OTHERS_READ))
    }

    @Test
    fun logoutKeepsRevisionAndSaltButClearsToken() {
        store.saveSession(sampleSession())
        val cleared = store.clearSession(store.loadSession())
        assertNull(cleared.token)
        assertNull(cleared.user)
        assertEquals("u1", cleared.vaultOwnerId)
        assertEquals("c2FsdA==", cleared.vaultSalt)
        assertEquals(7, cleared.revision)
        assertEquals("login@example.com", sampleSession().user!!.email)

        val reloaded = store.loadSession()
        assertNull(reloaded.token)
        assertEquals(7, reloaded.revision)
    }

    @Test
    fun cacheIsEncryptedAndReadableWithTheVaultKey() {
        val salt = VaultCrypto.generateSalt()
        val key = VaultCrypto.deriveKey("vault-passphrase", salt)
        val manifest = VaultManifest(
            updatedAt = 99,
            nodes = listOf(
                VaultNode(
                    id = "node-1",
                    name = "note.txt",
                    kind = VaultNode.KIND_FILE,
                    size = 12,
                    mime = "text/plain",
                    objectId = "d".repeat(64),
                    storage = VaultMapping.STORAGE_SYNC,
                ),
            ),
        )
        val cache = CachedVault(
            revision = 4,
            salt = Base64.getEncoder().encodeToString(salt),
            manifest = manifest,
            refs = mapOf("node-1" to LocalObjectRef("d".repeat(64), 12, 1000)),
            remoteOnly = setOf("remote-1"),
        )
        store.writeCache(cache, key)

        val raw = store.cacheFile.readBytes()
        val rawText = String(raw, Charsets.ISO_8859_1)
        assertFalse(rawText.contains("note.txt"))
        assertFalse(rawText.contains("node-1"))

        assertEquals(
            Base64.getEncoder().encodeToString(salt),
            String(store.cacheSalt()!!, Charsets.US_ASCII),
        )
        val restored = AccountStore(dir).readCache(key)!!
        assertEquals(4, restored.revision)
        assertEquals(manifest, restored.manifest)
        assertEquals(LocalObjectRef("d".repeat(64), 12, 1000), restored.refs["node-1"])
        assertEquals(setOf("remote-1"), restored.remoteOnly)
    }

    @Test
    fun wrongKeyCannotReadCache() {
        val salt = VaultCrypto.generateSalt()
        val key = VaultCrypto.deriveKey("vault-passphrase", salt)
        store.writeCache(CachedVault(1, "salt", VaultManifest(), emptyMap()), key)
        val wrong = VaultCrypto.deriveKey("another-passphrase", salt)
        var failed = false
        try {
            store.readCache(wrong)
        } catch (t: Throwable) {
            failed = true
        }
        assertTrue("cache must not decrypt with a different passphrase", failed)
    }
}
