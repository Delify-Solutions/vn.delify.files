package vn.delify.files.data.account

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.delify.files.sync.ProviderInfo

class PkceTest {
    @Test
    fun `challenge matches RFC 7636 vector`() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            Pkce.challenge(verifier),
        )
    }

    @Test
    fun `verifier uses the allowed alphabet and requested length`() {
        val verifier = Pkce.verifier()
        assertEquals(64, verifier.length)
        assertTrue(Regex("^[A-Za-z0-9._~-]{43,128}$").matches(verifier))
        assertTrue(verifier != Pkce.verifier())
    }

    @Test
    fun `state is unique and url safe`() {
        val first = Pkce.state()
        val second = Pkce.state()
        assertTrue(first != second)
        assertTrue(Regex("^[A-Za-z0-9_-]+$").matches(first))
    }

    @Test
    fun `authorization url carries PKCE parameters and keeps provider extras`() {
        val provider = ProviderInfo(
            id = "google",
            displayName = "Google",
            clientId = "client-123",
            authorizationEndpoint = "https://accounts.google.com/o/oauth2/v2/auth?prompt=login",
            scopes = listOf("openid", "email", "profile"),
            redirectUris = listOf(Pkce.REDIRECT_URI),
            extraParams = mapOf("access_type" to "offline"),
        )
        val url = Pkce.authorizationUrl(
            provider = provider,
            redirectUri = Pkce.REDIRECT_URI,
            codeChallenge = "challenge-value",
            state = "state-value",
        ).toHttpUrl()

        assertEquals("code", url.queryParameter("response_type"))
        assertEquals("client-123", url.queryParameter("client_id"))
        assertEquals(Pkce.REDIRECT_URI, url.queryParameter("redirect_uri"))
        assertEquals("state-value", url.queryParameter("state"))
        assertEquals("challenge-value", url.queryParameter("code_challenge"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals("openid email profile", url.queryParameter("scope"))
        assertEquals("login", url.queryParameter("prompt"))
        assertEquals("offline", url.queryParameter("access_type"))
    }
}
