package vn.delify.files.server

import java.net.URI
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale

enum class ProviderKind { GOOGLE, MICROSOFT, DISCORD, TELEGRAM }

/** How client credentials are presented to the token endpoint. */
enum class TokenEndpointAuth { FORM, BASIC }

data class OAuthProviderConfig(
    val id: String,
    val kind: ProviderKind,
    val displayName: String,
    val clientId: String,
    val clientSecret: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val scopes: List<String>,
    val extraParams: Map<String, String> = emptyMap(),
    val jwksUri: String? = null,
    val issuer: String? = null,
    val userInfoEndpoint: String? = null,
    val tokenEndpointAuth: TokenEndpointAuth = TokenEndpointAuth.FORM,
)

data class ServerConfig(
    val port: Int,
    val host: String,
    val dataDir: Path,
    val jwtSecret: String,
    val quotaBytes: Long,
    val publicUrl: String?,
    val oauthRedirectUris: List<String>,
    val providers: Map<String, OAuthProviderConfig>,
) {
    init {
        require(jwtSecret.length >= 32) { "SYNC_JWT_SECRET must contain at least 32 characters" }
        require(quotaBytes >= 0) { "SYNC_QUOTA_BYTES must be zero or greater" }
        require(port in 1..65535) { "PORT must be between 1 and 65535" }
        require(host.isNotBlank()) { "SYNC_HOST must not be blank" }
    }

    val databasePath: Path get() = dataDir.resolve("delify.db")
    val objectsDir: Path get() = dataDir.resolve("objects")
    val tmpDir: Path get() = dataDir.resolve("tmp")

    companion object {
        const val DEFAULT_QUOTA_BYTES: Long = 2L * 1024 * 1024 * 1024
        const val DEFAULT_REDIRECT_URIS = "delifyfiles://auth/callback,http://127.0.0.1:8787/auth/callback"

        fun fromEnv(env: Map<String, String> = System.getenv()): ServerConfig {
            val jwtSecret = env["SYNC_JWT_SECRET"]?.trim().orEmpty()
            check(jwtSecret.length >= 32) {
                "SYNC_JWT_SECRET is required and must contain at least 32 characters"
            }

            val dataDirValue = env["SYNC_DATA_DIR"]?.trim().orEmpty()
            check(dataDirValue.isNotEmpty()) { "SYNC_DATA_DIR is required" }

            val portValue = env["PORT"]?.trim()?.takeIf { it.isNotEmpty() }
            val port = if (portValue == null) {
                8787
            } else {
                portValue.toIntOrNull() ?: error("PORT must be a number")
            }
            val host = env["SYNC_HOST"]?.trim()?.takeIf { it.isNotEmpty() } ?: "0.0.0.0"

            val quota = env["SYNC_QUOTA_BYTES"]?.trim()?.takeIf { it.isNotEmpty() }?.let {
                it.toLongOrNull() ?: error("SYNC_QUOTA_BYTES must be a number")
            } ?: DEFAULT_QUOTA_BYTES
            check(quota >= 0) { "SYNC_QUOTA_BYTES must be zero or greater" }

            val redirectUris = parseRedirectUris(
                env["OAUTH_REDIRECT_URIS"]?.takeIf { it.isNotBlank() } ?: DEFAULT_REDIRECT_URIS,
            )

            val microsoftTenant = env["MICROSOFT_TENANT"]?.trim()?.takeIf { it.isNotEmpty() } ?: "common"
            check(Regex("^[A-Za-z0-9._-]+$").matches(microsoftTenant)) {
                "MICROSOFT_TENANT may only contain letters, digits, '.', '_' and '-'"
            }

            val providers = LinkedHashMap<String, OAuthProviderConfig>()

            provider(
                env = env,
                id = "google",
                kind = ProviderKind.GOOGLE,
                displayName = "Google",
                idVar = "GOOGLE_CLIENT_ID",
                secretVar = "GOOGLE_CLIENT_SECRET",
                authorizationEndpoint = "https://accounts.google.com/o/oauth2/v2/auth",
                tokenEndpoint = "https://oauth2.googleapis.com/token",
                jwksUri = "https://www.googleapis.com/oauth2/v3/certs",
                issuer = "https://accounts.google.com",
                scopes = listOf("openid", "email", "profile"),
                extraParams = mapOf("prompt" to "select_account"),
            )?.let { providers[it.id] = it }

            provider(
                env = env,
                id = "microsoft",
                kind = ProviderKind.MICROSOFT,
                displayName = "Microsoft",
                idVar = "MICROSOFT_CLIENT_ID",
                secretVar = "MICROSOFT_CLIENT_SECRET",
                authorizationEndpoint =
                    "https://login.microsoftonline.com/$microsoftTenant/oauth2/v2.0/authorize",
                tokenEndpoint = "https://login.microsoftonline.com/$microsoftTenant/oauth2/v2.0/token",
                jwksUri = "https://login.microsoftonline.com/$microsoftTenant/discovery/v2.0/keys",
                issuer = "https://login.microsoftonline.com/$microsoftTenant/v2.0",
                scopes = listOf("openid", "email", "profile"),
                extraParams = mapOf("prompt" to "select_account"),
            )?.let { providers[it.id] = it }

            provider(
                env = env,
                id = "discord",
                kind = ProviderKind.DISCORD,
                displayName = "Discord",
                idVar = "DISCORD_CLIENT_ID",
                secretVar = "DISCORD_CLIENT_SECRET",
                authorizationEndpoint = "https://discord.com/oauth2/authorize",
                tokenEndpoint = "https://discord.com/api/oauth2/token",
                userInfoEndpoint = "https://discord.com/api/users/@me",
                scopes = listOf("identify", "email"),
            )?.let { providers[it.id] = it }

            provider(
                env = env,
                id = "telegram",
                kind = ProviderKind.TELEGRAM,
                displayName = "Telegram",
                idVar = "TELEGRAM_CLIENT_ID",
                secretVar = "TELEGRAM_CLIENT_SECRET",
                authorizationEndpoint = "https://oauth.telegram.org/auth",
                tokenEndpoint = "https://oauth.telegram.org/token",
                jwksUri = "https://oauth.telegram.org/.well-known/jwks.json",
                issuer = "https://oauth.telegram.org",
                scopes = listOf("openid", "profile"),
                tokenEndpointAuth = TokenEndpointAuth.BASIC,
            )?.let { providers[it.id] = it }

            return ServerConfig(
                port = port,
                host = host,
                dataDir = Paths.get(dataDirValue).toAbsolutePath().normalize(),
                jwtSecret = jwtSecret,
                quotaBytes = quota,
                publicUrl = env["SYNC_PUBLIC_URL"]?.trim()?.takeIf { it.isNotEmpty() }?.trimEnd('/'),
                oauthRedirectUris = redirectUris,
                providers = providers,
            )
        }

        private fun provider(
            env: Map<String, String>,
            id: String,
            kind: ProviderKind,
            displayName: String,
            idVar: String,
            secretVar: String,
            authorizationEndpoint: String,
            tokenEndpoint: String,
            scopes: List<String>,
            jwksUri: String? = null,
            issuer: String? = null,
            userInfoEndpoint: String? = null,
            extraParams: Map<String, String> = emptyMap(),
            tokenEndpointAuth: TokenEndpointAuth = TokenEndpointAuth.FORM,
        ): OAuthProviderConfig? {
            val clientId = env[idVar]?.trim().orEmpty()
            val clientSecret = env[secretVar]?.trim().orEmpty()
            if (clientId.isEmpty() || clientSecret.isEmpty()) return null
            return OAuthProviderConfig(
                id = id,
                kind = kind,
                displayName = displayName,
                clientId = clientId,
                clientSecret = clientSecret,
                authorizationEndpoint = authorizationEndpoint,
                tokenEndpoint = tokenEndpoint,
                scopes = scopes,
                extraParams = extraParams,
                jwksUri = jwksUri,
                issuer = issuer,
                userInfoEndpoint = userInfoEndpoint,
                tokenEndpointAuth = tokenEndpointAuth,
            )
        }

        private fun parseRedirectUris(value: String): List<String> {
            val uris = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            check(uris.isNotEmpty()) { "OAUTH_REDIRECT_URIS must contain at least one URI" }
            uris.forEach { raw ->
                val uri = try {
                    URI(raw)
                } catch (e: Exception) {
                    error("OAUTH_REDIRECT_URIS contains an invalid URI: $raw")
                }
                check(uri.isAbsolute && !uri.scheme.isNullOrBlank()) {
                    "OAUTH_REDIRECT_URIS entries must be absolute URIs: $raw"
                }
                check(uri.fragment == null) {
                    "OAUTH_REDIRECT_URIS entries must not contain a fragment: $raw"
                }
            }
            return uris.distinct()
        }
    }
}

/**
 * Redirect URI policy.
 *
 * The statically configured list is authoritative for custom schemes (for example
 * `delifyfiles://auth/callback`). Desktop and CLI clients may instead start an ephemeral
 * loopback listener, so `http://127.0.0.1:<any-port>/auth/callback` and
 * `http://localhost:<any-port>/auth/callback` are always accepted.
 */
object RedirectPolicy {
    /** Loopback callbacks the server itself may use, including its own relay endpoint. */
    private val LOOPBACK_PATHS = setOf("/auth/callback", "/auth/relay/callback")

    fun isAllowed(redirectUri: String, allowlist: Collection<String>): Boolean {
        if (allowlist.any { it == redirectUri }) return true
        val uri = try {
            URI(redirectUri)
        } catch (e: Exception) {
            return false
        }
        if (uri.fragment != null) return false
        if (uri.rawUserInfo != null) return false
        if (uri.rawQuery != null) return false
        if (!uri.scheme.equals("http", ignoreCase = true)) return false
        if (uri.path !in LOOPBACK_PATHS) return false
        val host = uri.host ?: return false
        return host.lowercase(Locale.ROOT) == "127.0.0.1" || host.lowercase(Locale.ROOT) == "localhost"
    }
}
