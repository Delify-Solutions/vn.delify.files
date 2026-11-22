package vn.delify.files.desktop.account

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import vn.delify.files.crypto.EncFile
import vn.delify.files.sync.SyncApiClient
import vn.delify.files.sync.VaultCrypto
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

/**
 * Real round trip against a running sync server. Skipped unless `DELIFY_SYNC_E2E=1`,
 * because it needs the server process from the verification instructions.
 */
class SyncE2eTest {
    private val email = "login@example.com"
    private val password = "Password123"
    private val vaultPassphrase = "vault-pass-123"

    @Test
    fun emailPasswordVaultSyncRoundTrip() {
        assumeTrue("set DELIFY_SYNC_E2E=1 with a local server", System.getenv("DELIFY_SYNC_E2E") == "1")
        val baseUrl = System.getenv("DELIFY_SYNC_URL")?.takeIf { it.isNotBlank() }
            ?: "http://127.0.0.1:8787"
        val dir = kotlin.io.path.createTempDirectory("delify-e2e").toFile()
        val vaultDir = System.getenv("DELIFY_SYNC_VAULT_DIR")?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?: File(dir, "Vault")
        val store = AccountStore(File(dir, "config"))
        val controller = AccountController(store = store, browserOpener = { false })

        try {
            runBlocking {
                controller.initialize()
                assertTrue(controller.setServerUrl(baseUrl))
                controller.signIn(email, password, register = true)
                if (controller.state.value.user == null) {
                    assertTrue(
                        "register may report an existing account on a reused data dir",
                        controller.state.value.error?.contains("đã có tài khoản") == true,
                    )
                    controller.signIn(email, password, register = false)
                }
                val user = controller.state.value.user
                assertEquals(email, user?.email)

                if (controller.state.value.needsSetup) {
                    controller.setupVault(vaultPassphrase, vaultPassphrase)
                } else {
                    controller.unlock(vaultPassphrase)
                }
                assertEquals(VaultStatus.UNLOCKED, controller.state.value.vault)
                assertNull(controller.state.value.error)

                assertNull(controller.setVaultFolder(vaultDir))
                val note = File(vaultDir, "Demo/note.txt")
                note.parentFile.mkdirs()
                note.writeText("xin chào Delify")

                controller.syncNow()
                var state = controller.state.value
                assertNull(state.error)
                assertTrue("revision is pushed", state.revision > 0)
                assertTrue("quota usage is reported", state.usedBytes > 0)
                assertTrue("upload status is reported", state.status?.contains("tải lên") == true)
                assertTrue("sync keeps the passphrase out of the session file",
                    !store.sessionFile.readText().contains(vaultPassphrase))

                // Inspect the server-side ciphertext directly.
                val verifier = SyncApiClient(baseUrl)
                verifier.login(email, password)
                val serverState = verifier.state()
                val salt = Base64.getDecoder().decode(serverState.vaultSalt!!)
                val key = VaultCrypto.deriveKey(vaultPassphrase, salt)
                val manifestBytes = verifier.getManifest()
                val manifestText = String(manifestBytes, Charsets.ISO_8859_1)
                assertFalse(manifestText.contains("note.txt"))
                assertFalse(manifestText.contains("Demo"))
                assertFalse(manifestText.contains("xin chào"))
                val manifest = VaultCrypto.decryptManifest(manifestBytes, key)
                val node = manifest.nodes.single {
                    it.name == "note.txt" && it.deletedAt == null
                }
                val objectId = node.objectId ?: error("missing object id")
                val encryptedObject = verifier.getObject(objectId)
                assertFalse(String(encryptedObject, Charsets.ISO_8859_1).contains("xin chào"))

                val header = EncFile.parseHeader(encryptedObject, encryptedObject.size.toLong())
                val secret = EncFile.deriveKey(vaultPassphrase, header.salt)
                val plain = ByteArrayOutputStream()
                for (index in 0 until header.chunkCount()) {
                    val start = header.chunkCipherStart(index).toInt()
                    val length = header.chunkCipherLength(index).toInt()
                    plain.write(
                        EncFile.decryptChunk(
                            encryptedObject.copyOfRange(start, start + length),
                            index,
                            secret,
                            header,
                        ),
                    )
                }
                assertEquals("xin chào Delify", plain.toString(Charsets.UTF_8.name()))

                val cacheText = String(store.cacheFile.readBytes(), Charsets.ISO_8859_1)
                assertFalse("local manifest cache is encrypted", cacheText.contains("note.txt"))

                // Second sync must not upload anything or bump the revision.
                val usedBefore = state.usedBytes
                val revisionBefore = state.revision
                controller.syncNow()
                state = controller.state.value
                assertNull(state.error)
                assertTrue(
                    "second sync reports no changes",
                    state.status?.contains("Không có thay đổi") == true,
                )
                assertEquals(usedBefore, state.usedBytes)
                assertEquals(revisionBefore, state.revision)

                // Logout keeps files and revision, clears token/passphrase.
                val sessionToken = store.loadSession().token
                assertTrue("session token is persisted after login", sessionToken != null)
                controller.logout()
                assertEquals(VaultStatus.SIGNED_OUT, controller.state.value.vault)
                assertNull(controller.state.value.user)
                assertEquals(revisionBefore, controller.state.value.revision)
                assertNull(store.loadSession().token)
                assertTrue(note.isFile)
                assertFalse(store.sessionFile.readText().contains(sessionToken!!))

                // Same account: revision is preserved, unlock works again.
                controller.signIn(email, password, register = false)
                assertEquals(email, controller.state.value.user?.email)
                assertEquals(revisionBefore, controller.state.value.revision)
                controller.unlock(vaultPassphrase)
                assertEquals(VaultStatus.UNLOCKED, controller.state.value.vault)
                assertNull(controller.state.value.error)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
