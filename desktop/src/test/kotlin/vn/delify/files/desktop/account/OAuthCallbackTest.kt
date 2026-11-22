package vn.delify.files.desktop.account

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI

class OAuthCallbackTest {
    @Test
    fun pkceChallengeMatchesRfc7636Vector() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            Pkce.challenge(verifier),
        )
        assertEquals(64, Pkce.verifier().length)
        assertTrue(Pkce.state().length >= 32)
    }

    @Test
    fun acceptsCodeWithMatchingState() {
        val result = OAuthCallback.parse(
            mapOf("code" to "auth-code", "state" to "expected-state"),
            expectedState = "expected-state",
        )
        assertEquals(OAuthCallbackResult.Code("auth-code"), result)
    }

    @Test
    fun rejectsMismatchedStateBeforeReadingTheCode() {
        val result = OAuthCallback.parse(
            mapOf("code" to "attacker-code", "state" to "forged"),
            expectedState = "expected-state",
        )
        assertTrue(result is OAuthCallbackResult.Failure)
        assertTrue((result as OAuthCallbackResult.Failure).message.contains("state"))
    }

    @Test
    fun rejectsMissingState() {
        val result = OAuthCallback.parse(mapOf("code" to "x"), expectedState = "expected")
        assertTrue(result is OAuthCallbackResult.Failure)
    }

    @Test
    fun surfacesProviderErrorOnlyWithValidState() {
        val failure = OAuthCallback.parse(
            mapOf(
                "state" to "expected",
                "error" to "access_denied",
                "error_description" to "Người dùng huỷ",
            ),
            expectedState = "expected",
        )
        assertTrue(failure is OAuthCallbackResult.Failure)
        assertTrue((failure as OAuthCallbackResult.Failure).message.contains("Người dùng huỷ"))

        val forged = OAuthCallback.parse(
            mapOf("state" to "other", "error" to "access_denied"),
            expectedState = "expected",
        )
        assertTrue((forged as OAuthCallbackResult.Failure).message.contains("state"))
    }

    @Test
    fun missingCodeIsReported() {
        val result = OAuthCallback.parse(mapOf("state" to "s"), expectedState = "s")
        assertTrue(result is OAuthCallbackResult.Failure)
        assertTrue((result as OAuthCallbackResult.Failure).message.contains("mã uỷ quyền"))
    }

    @Test
    fun parsesAndDecodesQueryString() {
        val parsed = OAuthCallback.parseQuery("code=a%2Fb%2Bc&state=x+y&error_description=hai%20l%E1%BB%97i")
        assertEquals("a/b+c", parsed["code"])
        assertEquals("x y", parsed["state"])
        assertEquals("hai lỗi", parsed["error_description"])
        assertEquals("1=2", OAuthCallback.parseQuery("a=1=2")["a"])
        assertTrue(OAuthCallback.parseQuery(null).isEmpty())
    }

    @Test
    fun loopbackServerCapturesTheCodeAndCloses() = runBlocking {
        val server = LoopbackOAuthServer(expectedState = "state-123")
        try {
            server.start()
            assertTrue(server.redirectUri.startsWith("http://127.0.0.1:"))
            assertTrue(server.redirectUri.endsWith("/auth/callback"))
            val pending = async { server.await() }
            val status = withContext(Dispatchers.IO) {
                val url = URI("${server.redirectUri}?code=abc%20123&state=state-123").toURL()
                (url.openConnection() as HttpURLConnection).run {
                    requestMethod = "GET"
                    responseCode.also { inputStream?.use { stream -> stream.readBytes() } }
                }
            }
            assertEquals(200, status)
            assertEquals(OAuthCallbackResult.Code("abc 123"), pending.await())
        } finally {
            server.close()
        }
    }

    @Test
    fun loopbackServerRejectsForgedState() = runBlocking {
        val server = LoopbackOAuthServer(expectedState = "state-123")
        try {
            server.start()
            val pending = async { server.await() }
            val status = withContext(Dispatchers.IO) {
                val url = URI("${server.redirectUri}?code=abc&state=wrong").toURL()
                (url.openConnection() as HttpURLConnection).run {
                    requestMethod = "GET"
                    responseCode.also { errorStream?.use { stream -> stream.readBytes() } }
                }
            }
            assertEquals(400, status)
            val result = pending.await()
            assertTrue(result is OAuthCallbackResult.Failure)
            assertTrue((result as OAuthCallbackResult.Failure).message.contains("state"))
        } finally {
            server.close()
        }
    }
}
