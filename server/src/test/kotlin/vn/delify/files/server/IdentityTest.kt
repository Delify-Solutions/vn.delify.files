package vn.delify.files.server

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class IdentityTest {
    @Test
    fun verifiedEmailLinksAndUnverifiedCreatesNewAccount() {
        val dir = Files.createTempDirectory("delify-identity-test")
        val db = Database(dir.resolve("delify.db"), ServerConfig.DEFAULT_QUOTA_BYTES)
        try {
            val existing = db.createUser("shared@example.com", "hash", null, 1_000)

            val linked = db.loginWithIdentity(
                provider = "google",
                providerUserId = "google-user-1",
                verifiedEmail = "SHARED@example.com",
                displayName = "Google User",
                now = 2_000,
            )
            assertEquals(existing.id, linked.id)
            assertEquals("Google User", linked.displayName)

            // Repeating the same provider identity returns the same account.
            val repeated = db.loginWithIdentity(
                provider = "google",
                providerUserId = "google-user-1",
                verifiedEmail = null,
                displayName = null,
                now = 3_000,
            )
            assertEquals(linked.id, repeated.id)

            // An unverified provider email must not link to an existing account.
            val unverified = db.loginWithIdentity(
                provider = "discord",
                providerUserId = "discord-user-1",
                verifiedEmail = null,
                displayName = "Discord User",
                now = 4_000,
            )
            assertNotEquals(existing.id, unverified.id)
            assertTrue(unverified.email.endsWith("@oauth.delify.invalid"))
        } finally {
            db.close()
            dir.toFile().deleteRecursively()
        }
    }
}
