package vn.delify.files.sync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultCryptoTest {

    private val crypto = VaultCrypto
    private val passphrase = "mật-khẩu-vault-123"
    private val salt = ByteArray(16) { (it * 7 + 3).toByte() }

    @Test
    fun manifestRoundTripHidesPlaintext() {
        val manifest = VaultManifest(
            updatedAt = 1_730_000_000_000,
            nodes = listOf(
                node("folder-1", "Photos", VaultNode.KIND_FOLDER, updatedAt = 10),
                node(
                    "file-1",
                    "secret.txt",
                    VaultNode.KIND_FILE,
                    parentId = "folder-1",
                    updatedAt = 20,
                    objectId = "a".repeat(64),
                ),
            ),
        )

        val key = crypto.deriveKey(passphrase, salt)
        val ciphertext = crypto.encryptManifest(manifest, key)

        assertTrue(ciphertext.size > VaultCrypto.NONCE_SIZE + VaultCrypto.TAG_BYTES)
        assertFalse(ciphertext.toString(Charsets.ISO_8859_1).contains("secret.txt"))

        val decrypted = crypto.decryptManifest(ciphertext, key)
        assertEquals(manifest, decrypted)
        assertEquals(manifest, crypto.decryptManifest(ciphertext, passphrase, salt))
    }

    @Test
    fun wrongPassphraseThrowsTypedException() {
        val ciphertext = crypto.encryptManifest(VaultManifest(), passphrase, salt)
        val wrongKey = crypto.deriveKey("not-the-passphrase", salt)

        assertThrows(WrongPassphraseException::class.java) {
            crypto.decryptManifest(ciphertext, wrongKey)
        }
        assertThrows(WrongPassphraseException::class.java) {
            crypto.decryptManifest(ciphertext, "not-the-passphrase", salt)
        }
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val ciphertext = crypto.encryptManifest(VaultManifest(), passphrase, salt)
        ciphertext[ciphertext.lastIndex] = (ciphertext.last().toInt() xor 0x01).toByte()

        assertThrows(WrongPassphraseException::class.java) {
            crypto.decryptManifest(ciphertext, passphrase, salt)
        }
    }

    @Test
    fun keyDerivationIsDeterministicAnd256Bits() {
        val first = crypto.deriveKey(passphrase, salt)
        val second = crypto.deriveKey(passphrase, salt)

        assertEquals(32, first.encoded.size)
        assertArrayEquals(first.encoded, second.encoded)

        val otherSalt = ByteArray(16) { (it + 1).toByte() }
        assertNotEquals(
            first.encoded.joinToString(""),
            crypto.deriveKey(passphrase, otherSalt).encoded.joinToString(""),
        )
    }

    @Test
    fun iterationCountChangesDerivedKey() {
        val quick = crypto.deriveKey(passphrase, salt, iterations = 1_000)
        val slower = crypto.deriveKey(passphrase, salt, iterations = 2_000)

        assertNotEquals(
            quick.encoded.joinToString(""),
            slower.encoded.joinToString(""),
        )
    }

    @Test
    fun generatedSaltsAreUniqueAndSized() {
        val a = crypto.generateSalt()
        val b = crypto.generateSalt()

        assertEquals(VaultCrypto.SALT_SIZE, a.size)
        assertFalse(a.contentEquals(b))
    }

    private fun node(
        id: String,
        name: String,
        kind: String,
        parentId: String? = null,
        updatedAt: Long,
        objectId: String? = null,
    ) = VaultNode(
        id = id,
        parentId = parentId,
        name = name,
        kind = kind,
        size = if (kind == VaultNode.KIND_FILE) 42 else 0,
        mime = if (kind == VaultNode.KIND_FILE) "text/plain" else null,
        objectId = objectId,
        createdAt = 1,
        updatedAt = updatedAt,
    )
}
