package vn.delify.files.data.account

import okhttp3.HttpUrl.Companion.toHttpUrl
import vn.delify.files.sync.ProviderInfo
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * PKCE (RFC 7636) helpers for the OAuth authorization-code flow.
 *
 * The verifier and state stay on the device. Only the S256 challenge is sent to the
 * authorization endpoint.
 */
object Pkce {
    const val REDIRECT_URI = "delifyfiles://auth/callback"

    private val random = SecureRandom()
    private const val ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

    /** Generates a code verifier of [length] characters (RFC 7636 allows 43..128). */
    fun verifier(length: Int = 64): String {
        require(length in 43..128) { "PKCE verifier length must be between 43 and 128" }
        val builder = StringBuilder(length)
        repeat(length) { builder.append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        return builder.toString()
    }

    /** Base64url(SHA-256(verifier)) without padding. */
    fun challenge(verifier: String): String {
        require(verifier.length in 43..128) { "PKCE verifier length must be between 43 and 128" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /** Random, URL-safe state value used to reject forged callbacks. */
    fun state(): String {
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /**
     * Builds the browser authorization URL. Existing query parameters on the provider
     * endpoint are preserved.
     */
    fun authorizationUrl(
        provider: ProviderInfo,
        redirectUri: String,
        codeChallenge: String,
        state: String,
        scopeSeparator: String = " ",
    ): String {
        require(provider.authorizationEndpoint.isNotBlank()) {
            "Provider ${provider.id} has no authorization endpoint"
        }
        val builder = provider.authorizationEndpoint.toHttpUrl().newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", provider.clientId)
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", codeChallenge)
            .addQueryParameter("code_challenge_method", "S256")
        val scopes = provider.scopes.filter { it.isNotBlank() }
        if (scopes.isNotEmpty()) {
            builder.addQueryParameter("scope", scopes.joinToString(scopeSeparator))
        }
        provider.extraParams.forEach { (key, value) ->
            if (key.isNotBlank()) builder.addQueryParameter(key, value)
        }
        return builder.build().toString()
    }
}
