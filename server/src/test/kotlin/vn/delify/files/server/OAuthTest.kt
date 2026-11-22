package vn.delify.files.server

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OAuthTest {
    @Test
    fun redirectUriAllowlist() {
        val allowlist = listOf("delifyfiles://auth/callback")

        assertTrue(RedirectPolicy.isAllowed("delifyfiles://auth/callback", allowlist))
        assertFalse(RedirectPolicy.isAllowed("delifyfiles://evil/callback", allowlist))

        assertTrue(RedirectPolicy.isAllowed("http://127.0.0.1:49152/auth/callback", allowlist))
        assertTrue(RedirectPolicy.isAllowed("http://localhost:31245/auth/callback", allowlist))
        assertFalse(RedirectPolicy.isAllowed("http://127.0.0.1:49152/other", allowlist))
        assertFalse(RedirectPolicy.isAllowed("http://127.0.0.1:49152/auth/callback?next=evil", allowlist))
        assertFalse(RedirectPolicy.isAllowed("http://127.0.0.1.evil.example:49152/auth/callback", allowlist))
        assertFalse(RedirectPolicy.isAllowed("https://127.0.0.1:49152/auth/callback", allowlist))
        assertFalse(RedirectPolicy.isAllowed("https://evil.example/auth/callback", allowlist))
    }

    @Test
    fun configuredProviderListedWithoutSecrets() = serverTest(
        providers = mapOf("google" to fakeProvider()),
    ) { client ->
        val response = client.get("/auth/providers")
        assertEquals(HttpStatusCode.OK, response.status)
        val text = response.bodyAsText()
        assertFalse(text.contains("test-client-secret-value"))
        assertFalse(text.contains("clientSecret"))

        val provider = parseJson(text)["providers"]!!.jsonArray.single().jsonObject
        assertEquals("google", provider.string("id"))
        assertEquals("Google", provider.string("displayName"))
        assertEquals("test-client-id.apps.googleusercontent.com", provider.string("clientId"))
        assertEquals("https://example.invalid/authorize", provider.string("authorizationEndpoint"))
        assertTrue(provider["scopes"]!!.jsonArray.isNotEmpty())
    }

    @Test
    fun oauthRejectsDisallowedRedirectUri() = serverTest(
        providers = mapOf("google" to fakeProvider()),
    ) { client ->
        val verifier = "a".repeat(64)
        val response = client.postJson(
            "/auth/oauth/google",
            """{"code":"abc","codeVerifier":"$verifier","redirectUri":"https://evil.example/auth/callback"}""",
        )
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("invalid_redirect_uri", parseJson(response.bodyAsText()).string("error"))
    }

    @Test
    fun unconfiguredProviderIsNotAvailable() = serverTest { client ->
        val verifier = "b".repeat(64)
        val response = client.postJson(
            "/auth/oauth/google",
            """{"code":"abc","codeVerifier":"$verifier","redirectUri":"http://127.0.0.1:9999/auth/callback"}""",
        )
        assertEquals(HttpStatusCode.NotFound, response.status)
    }
}
