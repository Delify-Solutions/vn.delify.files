package vn.delify.files.server

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.json.jsonObject
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Proves the relay path used for Google: the provider only ever sees an HTTPS callback on
 * the server, and the app still ends up in the same account (same encrypted vault) that
 * needs the vault passphrase to read.
 */
class OAuthRelayTest {

    @Test
    fun relayHandsBackTheSameAccountAndVault() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val publicKey = keyPair.public as RSAPublicKey
        val clientId = "relay-client-id"
        val now = System.currentTimeMillis()

        val idToken = JWT.create()
            .withKeyId("relay-key")
            .withIssuer("https://accounts.google.com")
            .withAudience(clientId)
            .withSubject("relay-subject")
            .withIssuedAt(Date(now))
            .withExpiresAt(Date(now + 300_000))
            .withClaim("email", "relay@example.com")
            .withClaim("email_verified", true)
            .sign(Algorithm.RSA256(publicKey, keyPair.private as java.security.interfaces.RSAPrivateKey))

        val jwks = """
            {"keys":[{"kty":"RSA","kid":"relay-key","use":"sig","alg":"RS256",
              "n":"${base64Url(publicKey.modulus.toByteArray())}",
              "e":"${base64Url(publicKey.publicExponent.toByteArray())}"}]}
        """.trimIndent()

        MockOidcServer(idToken, jwks).use { mock ->
            val provider = OAuthProviderConfig(
                id = "google",
                kind = ProviderKind.GOOGLE,
                displayName = "Google",
                clientId = clientId,
                clientSecret = "relay-secret",
                authorizationEndpoint = "${mock.baseUrl}/authorize",
                tokenEndpoint = "${mock.baseUrl}/token",
                scopes = listOf("openid", "email", "profile"),
                jwksUri = "${mock.baseUrl}/jwks.json",
                issuer = "https://accounts.google.com",
            )

            relayServerTest(providers = mapOf("google" to provider)) { client ->
                val existing = client.register("relay@example.com", "relay-password-1")
                val existingId = existing["user"]!!.jsonObject.string("id")

                // Step 1: the app asks the relay to start.
                val start = client.postJson(
                    "/auth/relay/start",
                    """{"provider":"google","deviceName":"mac","appRedirect":"delifyfiles://auth/callback"}""",
                )
                assertEquals(HttpStatusCode.OK, start.status)
                val startBody = parseJson(start.bodyAsText())
                val state = requireNotNull(startBody.string("state"))
                val url = requireNotNull(startBody.string("url"))
                assertTrue(url.startsWith("${mock.baseUrl}/authorize?"))
                assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1"))
                assertTrue(url.contains("code_challenge_method=S256"))

                // Step 2: the provider redirects to the server callback.
                val callback = client.get("/auth/relay/callback?state=$state&code=auth-code")
                assertEquals(HttpStatusCode.Found, callback.status)
                val location = requireNotNull(callback.headers[HttpHeaders.Location])
                assertTrue(location.startsWith("delifyfiles://auth/callback?"))
                val oneTime = location.substringAfter("code=").substringBefore('&')

                // Step 3: the app redeems the one-time code.
                val redeem = client.postJson("/auth/relay/redeem", """{"code":"$oneTime"}""")
                assertEquals(HttpStatusCode.OK, redeem.status)
                val token = requireNotNull(parseJson(redeem.bodyAsText()).string("token"))

                val me = parseJson(
                    client.get("/auth/me") { header(HttpHeaders.Authorization, "Bearer $token") }
                        .bodyAsText(),
                )["user"]!!.jsonObject
                assertEquals(existingId, me.string("id"))
                assertEquals("relay@example.com", me.string("email"))

                // The one-time code is single use.
                assertEquals(
                    HttpStatusCode.Unauthorized,
                    client.postJson("/auth/relay/redeem", """{"code":"$oneTime"}""").status,
                )
                // Unknown state is rejected, so a forged callback cannot mint tokens.
                assertEquals(
                    HttpStatusCode.Gone,
                    client.get("/auth/relay/callback?state=forged&code=x").status,
                )
            }
        }
    }

    @Test
    fun relayRejectsForeignAppRedirect() = serverTest(providers = mapOf("google" to fakeProvider())) { client ->
        val response = client.postJson(
            "/auth/relay/start",
            """{"provider":"google","appRedirect":"https://evil.example/cb"}""",
        )
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun relayHidesUnconfiguredProviders() = serverTest { client ->
        val response = client.postJson(
            "/auth/relay/start",
            """{"provider":"google","appRedirect":"delifyfiles://auth/callback"}""",
        )
        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    private fun base64Url(bytes: ByteArray): String {
        val positive = if (bytes.size > 1 && bytes[0] == 0.toByte()) bytes.copyOfRange(1, bytes.size) else bytes
        return Base64.getUrlEncoder().withoutPadding().encodeToString(positive)
    }

    private class MockOidcServer(idToken: String, jwks: String) : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

        init {
            server.createContext("/token") { exchange ->
                val bytes = """{"id_token":"$idToken","token_type":"Bearer"}""".toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            server.createContext("/jwks.json") { exchange ->
                val bytes = jwks.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            server.start()
        }

        override fun close() {
            server.stop(0)
        }
    }
}

/**
 * Variant of [serverTest] whose client does not follow redirects, so the relay's
 * `Location: delifyfiles://…` header can be asserted without the test client trying to
 * dial a custom scheme.
 */
private fun relayServerTest(
    providers: Map<String, OAuthProviderConfig>,
    block: suspend (HttpClient) -> Unit,
) = io.ktor.server.testing.testApplication {
    val dir = java.nio.file.Files.createTempDirectory("delify-relay-test")
    try {
        application { module(testConfig(dir, providers = providers)) }
        val client = createClient { followRedirects = false }
        block(client)
    } finally {
        dir.toFile().deleteRecursively()
    }
}
