package vn.delify.files.server

import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class OAuthService(
    private val config: ServerConfig,
    private val http: HttpClient,
) {
    private val log = LoggerFactory.getLogger(OAuthService::class.java)
    private val jwkProviders = ConcurrentHashMap<String, JwkProvider>()

    fun publicProviders(): List<PublicProviderDto> = config.providers.values.map { provider ->
        PublicProviderDto(
            id = provider.id,
            displayName = provider.displayName,
            clientId = provider.clientId,
            authorizationEndpoint = provider.authorizationEndpoint,
            scopes = provider.scopes,
            redirectUris = config.oauthRedirectUris,
            extraParams = provider.extraParams,
        )
    }

    suspend fun authenticate(providerId: String, request: OAuthLoginRequest): ProviderIdentity {
        val provider = config.providers[providerId]
            ?: notFound("provider_not_configured", "This sign-in provider is not configured")

        if (!RedirectPolicy.isAllowed(request.redirectUri, config.oauthRedirectUris)) {
            badRequest("invalid_redirect_uri", "The redirect URI is not allowed")
        }
        if (request.code.isBlank() || request.code.length > 8192) {
            badRequest("invalid_code", "Missing authorization code")
        }
        if (!isValidPkceVerifier(request.codeVerifier)) {
            badRequest("invalid_code_verifier", "Invalid PKCE code verifier")
        }

        return try {
            if (provider.kind == ProviderKind.DISCORD) {
                discordIdentity(provider, request)
            } else {
                oidcIdentity(provider, request)
            }
        } catch (e: ApiException) {
            throw e
        } catch (e: OAuthFailureException) {
            log.warn("OAuth sign-in failed for {}: {}", provider.id, e.message)
            throw ApiException(io.ktor.http.HttpStatusCode.Unauthorized, "oauth_failed", OAUTH_ERROR)
        } catch (e: Exception) {
            log.warn("OAuth sign-in failed for {}: {}", provider.id, e.javaClass.simpleName)
            throw ApiException(io.ktor.http.HttpStatusCode.Unauthorized, "oauth_failed", OAUTH_ERROR)
        }
    }

    private suspend fun oidcIdentity(
        provider: OAuthProviderConfig,
        request: OAuthLoginRequest,
    ): ProviderIdentity {
        val tokens = exchangeCode(provider, request)
        val idToken = tokens.string("id_token")
            ?: throw OAuthFailureException("token response did not include an id_token")
        val payload = verifyIdToken(provider, idToken)

        val subject = payload.string("sub")?.takeIf { it.length <= 512 }
            ?: throw OAuthFailureException("id_token did not include a subject")
        val email = payload.string("email")
        val verified = when (provider.kind) {
            ProviderKind.GOOGLE -> payload.boolean("email_verified") ?: false
            ProviderKind.MICROSOFT -> payload.boolean("email_verified") ?: (email != null)
            ProviderKind.TELEGRAM -> payload.boolean("email_verified") ?: false
            ProviderKind.DISCORD -> false
        }
        val displayName = payload.string("name")
            ?: payload.string("preferred_username")
            ?: payload.string("given_name")
            ?: email?.substringBefore('@')

        return ProviderIdentity(
            provider = provider.id,
            providerUserId = subject,
            email = email,
            emailVerified = verified,
            displayName = displayName,
        )
    }

    private suspend fun discordIdentity(
        provider: OAuthProviderConfig,
        request: OAuthLoginRequest,
    ): ProviderIdentity {
        val tokens = exchangeCode(provider, request)
        val accessToken = tokens.string("access_token")
            ?: throw OAuthFailureException("token response did not include an access_token")
        val userInfoEndpoint = provider.userInfoEndpoint
            ?: throw OAuthFailureException("provider has no userinfo endpoint")

        val response = http.get(userInfoEndpoint) {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
        }
        if (!response.status.isSuccess()) {
            throw OAuthFailureException("userinfo endpoint returned HTTP ${response.status.value}")
        }
        val user = parseJsonObject(response.bodyAsText())
        val id = user.string("id") ?: throw OAuthFailureException("userinfo did not include an id")
        val verified = user.boolean("verified") ?: false
        val email = user.string("email")
        val displayName = user.string("global_name")
            ?: user.string("username")
            ?: email?.substringBefore('@')

        return ProviderIdentity(
            provider = provider.id,
            providerUserId = id,
            email = email,
            emailVerified = verified,
            displayName = displayName,
        )
    }

    private suspend fun exchangeCode(
        provider: OAuthProviderConfig,
        request: OAuthLoginRequest,
    ): JsonObject {
        val form = Parameters.build {
            append("grant_type", "authorization_code")
            append("code", request.code)
            append("redirect_uri", request.redirectUri)
            append("code_verifier", request.codeVerifier)
            if (provider.tokenEndpointAuth == TokenEndpointAuth.FORM) {
                append("client_id", provider.clientId)
                append("client_secret", provider.clientSecret)
            }
        }

        val response = http.post(provider.tokenEndpoint) {
            contentType(ContentType.Application.FormUrlEncoded)
            if (provider.tokenEndpointAuth == TokenEndpointAuth.BASIC) {
                val credentials = "${provider.clientId}:${provider.clientSecret}"
                val basic = Base64.getEncoder()
                    .encodeToString(credentials.toByteArray(StandardCharsets.UTF_8))
                header(HttpHeaders.Authorization, "Basic $basic")
            }
            setBody(FormDataContent(form))
        }

        val body = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw OAuthFailureException("token endpoint returned HTTP ${response.status.value}")
        }
        return parseJsonObject(body)
    }

    private fun verifyIdToken(provider: OAuthProviderConfig, idToken: String): JsonObject {
        val decoded = try {
            JWT.decode(idToken)
        } catch (e: Exception) {
            throw OAuthFailureException("id_token could not be decoded")
        }
        val keyId = decoded.keyId ?: throw OAuthFailureException("id_token has no key id")
        val key = signingAlgorithm(provider, keyId)
        try {
            JWT.require(key)
                .acceptExpiresAt(60)
                .build()
                .verify(idToken)
        } catch (e: JWTVerificationException) {
            throw OAuthFailureException("id_token signature or lifetime check failed")
        }

        val payload = decodePayload(idToken)
        val nowSeconds = System.currentTimeMillis() / 1000
        val expiresAt = payload.long("exp")
            ?: throw OAuthFailureException("id_token has no expiry")
        if (expiresAt <= nowSeconds - 60) {
            throw OAuthFailureException("id_token is expired")
        }
        val audience = payload.audience()
        if (provider.clientId !in audience) {
            throw OAuthFailureException("id_token audience mismatch")
        }
        val issuer = payload.string("iss") ?: throw OAuthFailureException("id_token has no issuer")
        if (!issuerMatches(provider, issuer)) {
            throw OAuthFailureException("id_token issuer mismatch")
        }
        return payload
    }

    private fun issuerMatches(provider: OAuthProviderConfig, issuer: String): Boolean =
        when (provider.kind) {
            ProviderKind.GOOGLE ->
                issuer == "https://accounts.google.com" || issuer == "accounts.google.com"
            ProviderKind.MICROSOFT -> MICROSOFT_ISSUER.matches(issuer)
            else -> provider.issuer != null && issuer == provider.issuer
        }

    private fun signingAlgorithm(provider: OAuthProviderConfig, keyId: String): Algorithm {
        val jwksUri = provider.jwksUri
            ?: throw OAuthFailureException("provider has no JWKS URI")
        val providerKeys = jwkProviders.computeIfAbsent(provider.id) {
            try {
                JwkProviderBuilder(URI.create(jwksUri).toURL())
                    .cached(true)
                    .timeouts(5000, 5000)
                    .build()
            } catch (e: Exception) {
                throw OAuthFailureException("JWKS provider could not be created")
            }
        }
        return try {
            val jwk = providerKeys.get(keyId)
            when (val key = jwk.publicKey) {
                is RSAPublicKey -> Algorithm.RSA256(key, null)
                is ECPublicKey -> when (jwk.algorithm) {
                    "ES256" -> Algorithm.ECDSA256(key, null)
                    "ES384" -> Algorithm.ECDSA384(key, null)
                    "ES512" -> Algorithm.ECDSA512(key, null)
                    else -> throw OAuthFailureException("unsupported EC signing algorithm")
                }
                else -> throw OAuthFailureException("unsupported JWKS key type")
            }
        } catch (e: OAuthFailureException) {
            throw e
        } catch (e: Exception) {
            throw OAuthFailureException("JWKS key was not found")
        }
    }

    private fun decodePayload(token: String): JsonObject {
        val parts = token.split('.')
        if (parts.size != 3) throw OAuthFailureException("id_token is malformed")
        return try {
            val bytes = Base64.getUrlDecoder().decode(parts[1])
            parseJsonObject(String(bytes, StandardCharsets.UTF_8))
        } catch (e: Exception) {
            throw OAuthFailureException("id_token payload is malformed")
        }
    }

    private fun parseJsonObject(value: String): JsonObject {
        val element = try {
            Json.parseToJsonElement(value)
        } catch (e: Exception) {
            throw OAuthFailureException("provider returned malformed JSON")
        }
        return element as? JsonObject ?: throw OAuthFailureException("provider returned unexpected JSON")
    }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.boolean(name: String): Boolean? {
        val primitive = this[name] as? JsonPrimitive ?: return null
        if (primitive.isString) {
            return when (primitive.content.trim().lowercase(Locale.ROOT)) {
                "true" -> true
                "false" -> false
                else -> null
            }
        }
        return primitive.booleanOrNull
    }

    private fun JsonObject.long(name: String): Long? =
        (this[name] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.audience(): List<String> {
        val claim = this["aud"] ?: return emptyList()
        return when (claim) {
            is JsonArray -> claim.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> listOfNotNull(claim.contentOrNull)
            else -> emptyList()
        }
    }

    companion object {
        private const val OAUTH_ERROR = "Could not sign in with this provider"
        private val MICROSOFT_ISSUER =
            Regex("^https://login\\.microsoftonline\\.com/[A-Za-z0-9._-]+/v2\\.0$")
    }
}
