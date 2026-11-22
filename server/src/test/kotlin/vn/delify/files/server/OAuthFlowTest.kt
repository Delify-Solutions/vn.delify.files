package vn.delify.files.server

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.jsonObject
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class OAuthFlowTest {
    @Test
    fun oidcCodeExchangeLinksVerifiedEmail() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val publicKey = keyPair.public as RSAPublicKey
        val clientId = "flow-client-id"
        val now = System.currentTimeMillis()

        val idToken = JWT.create()
            .withKeyId("test-key")
            .withIssuer("https://accounts.google.com")
            .withAudience(clientId)
            .withSubject("provider-subject-1")
            .withIssuedAt(Date(now))
            .withExpiresAt(Date(now + 300_000))
            .withClaim("email", "flow@example.com")
            .withClaim("email_verified", true)
            .withClaim("name", "Flow User")
            .sign(Algorithm.RSA256(publicKey, keyPair.private as java.security.interfaces.RSAPrivateKey))

        val jwks = """
            {"keys":[{"kty":"RSA","kid":"test-key","use":"sig","alg":"RS256",
              "n":"${base64Url(publicKey.modulus.toByteArray())}",
              "e":"${base64Url(publicKey.publicExponent.toByteArray())}"}]}
        """.trimIndent()

        MockOidcServer(idToken, jwks).use { mock ->
            val provider = OAuthProviderConfig(
                id = "google",
                kind = ProviderKind.GOOGLE,
                displayName = "Google",
                clientId = clientId,
                clientSecret = "flow-client-secret",
                authorizationEndpoint = "${mock.baseUrl}/authorize",
                tokenEndpoint = "${mock.baseUrl}/token",
                scopes = listOf("openid", "email", "profile"),
                jwksUri = "${mock.baseUrl}/jwks.json",
                issuer = "https://accounts.google.com",
            )

            serverTest(providers = mapOf("google" to provider)) { client ->
                // An existing password account with the same verified email must be linked.
                val existingToken = client.registerToken("flow@example.com")
                val me = client.get("/auth/me") {
                    header(HttpHeaders.Authorization, "Bearer $existingToken")
                }
                val existingId = parseJson(me.bodyAsText())["user"]!!.jsonObject.string("id")

                val verifier = "v".repeat(64)
                val response = client.postJson(
                    "/auth/oauth/google",
                    """{"code":"auth-code","codeVerifier":"$verifier","redirectUri":"http://127.0.0.1:45555/auth/callback","deviceName":"desktop"}""",
                )
                assertEquals(HttpStatusCode.OK, response.status)
                val body = parseJson(response.bodyAsText())
                assertNotNull(body.string("token"))
                assertEquals(existingId, body["user"]!!.jsonObject.string("id"))
                assertEquals("flow@example.com", body["user"]!!.jsonObject.string("email"))
            }
        }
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
                respond(exchange, """{"id_token":"$idToken","token_type":"Bearer"}""")
            }
            server.createContext("/jwks.json") { exchange ->
                respond(exchange, jwks)
            }
            server.start()
        }

        private fun respond(exchange: com.sun.net.httpserver.HttpExchange, body: String) {
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        override fun close() {
            server.stop(0)
        }
    }
}
