package vn.delify.files.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConfigTest {
    private val base = mapOf(
        "SYNC_JWT_SECRET" to TEST_SECRET,
        "SYNC_DATA_DIR" to "/tmp/delify-config-test",
    )

    @Test
    fun defaultsApplied() {
        val config = ServerConfig.fromEnv(base)
        assertEquals(8787, config.port)
        assertEquals("0.0.0.0", config.host)
        assertEquals(ServerConfig.DEFAULT_QUOTA_BYTES, config.quotaBytes)
        assertTrue(config.providers.isEmpty())
        assertEquals(
            listOf(
                "delifyfiles://auth/callback",
                "http://127.0.0.1:8787/auth/callback",
            ),
            config.oauthRedirectUris,
        )
    }

    @Test
    fun jwtSecretRequiredAndLongEnough() {
        assertFailsWith<IllegalStateException> {
            ServerConfig.fromEnv(mapOf("SYNC_DATA_DIR" to "/tmp/delify-config-test"))
        }
        assertFailsWith<IllegalStateException> {
            ServerConfig.fromEnv(
                mapOf(
                    "SYNC_JWT_SECRET" to "too-short",
                    "SYNC_DATA_DIR" to "/tmp/delify-config-test",
                ),
            )
        }
    }

    @Test
    fun dataDirRequiredAndPortValidated() {
        assertFailsWith<IllegalStateException> {
            ServerConfig.fromEnv(mapOf("SYNC_JWT_SECRET" to TEST_SECRET))
        }
        assertFailsWith<IllegalStateException> {
            ServerConfig.fromEnv(base + ("PORT" to "not-a-number"))
        }
        assertFailsWith<IllegalArgumentException> {
            ServerConfig.fromEnv(base + ("PORT" to "70000"))
        }
    }

    @Test
    fun providerRequiresBothCredentials() {
        val idOnly = ServerConfig.fromEnv(base + ("GOOGLE_CLIENT_ID" to "client-id"))
        assertFalse(idOnly.providers.containsKey("google"))

        val configured = ServerConfig.fromEnv(
            base + mapOf(
                "GOOGLE_CLIENT_ID" to "client-id",
                "GOOGLE_CLIENT_SECRET" to "client-secret",
                "MICROSOFT_CLIENT_ID" to "ms-id",
                "MICROSOFT_CLIENT_SECRET" to "ms-secret",
                "DISCORD_CLIENT_SECRET" to "discord-secret",
                "TELEGRAM_CLIENT_ID" to "tg-id",
                "TELEGRAM_CLIENT_SECRET" to "tg-secret",
            ),
        )
        assertTrue(configured.providers.containsKey("google"))
        assertEquals("https://accounts.google.com/o/oauth2/v2/auth", configured.providers["google"]?.authorizationEndpoint)
        assertEquals("https://oauth.telegram.org/auth", configured.providers["telegram"]?.authorizationEndpoint)
        assertEquals(TokenEndpointAuth.BASIC, configured.providers["telegram"]?.tokenEndpointAuth)
        assertTrue(configured.providers.containsKey("microsoft"))
        assertFalse(configured.providers.containsKey("discord"))
    }
}
