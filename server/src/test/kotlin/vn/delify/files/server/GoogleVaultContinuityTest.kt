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
import vn.delify.files.sync.VaultCrypto
import vn.delify.files.sync.VaultManifest
import vn.delify.files.sync.VaultNode
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The product promise, end to end: a Google login on a second device opens the same
 * account, so the same encrypted vault is returned — and it still requires the vault
 * passphrase. A lost passphrase means the bytes are unrecoverable.
 */
class GoogleVaultContinuityTest {

    @Test
    fun googleLoginSeesSameVaultAndStillNeedsThePassphrase() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val publicKey = keyPair.public as RSAPublicKey
        val clientId = "continuity-client-id"
        val now = System.currentTimeMillis()

        val idToken = JWT.create()
            .withKeyId("continuity-key")
            .withIssuer("https://accounts.google.com")
            .withAudience(clientId)
            .withSubject("google-subject-continuity")
            .withIssuedAt(Date(now))
            .withExpiresAt(Date(now + 300_000))
            .withClaim("email", "owner@example.com")
            .withClaim("email_verified", true)
            .withClaim("name", "Owner")
            .sign(Algorithm.RSA256(publicKey, keyPair.private as java.security.interfaces.RSAPrivateKey))

        val jwks = """
            {"keys":[{"kty":"RSA","kid":"continuity-key","use":"sig","alg":"RS256",
              "n":"${base64Url(publicKey.modulus.toByteArray())}",
              "e":"${base64Url(publicKey.publicExponent.toByteArray())}"}]}
        """.trimIndent()

        val provider = OAuthProviderConfig(
            id = "google",
            kind = ProviderKind.GOOGLE,
            displayName = "Google",
            clientId = clientId,
            clientSecret = "continuity-secret",
            authorizationEndpoint = "https://example.invalid/authorize",
            tokenEndpoint = "https://example.invalid/token",
            scopes = listOf("openid", "email", "profile"),
            jwksUri = "https://example.invalid/jwks.json",
            issuer = "https://accounts.google.com",
        )

        MockOidcServer(idToken, jwks).use { mock ->
            val provider = provider.copy(
                tokenEndpoint = "${mock.baseUrl}/token",
                jwksUri = "${mock.baseUrl}/jwks.json",
            )

            serverTest(providers = mapOf("google" to provider)) { client ->
                // Laptop: password account, vault passphrase created, one file pushed.
                val laptopToken = client.registerToken("owner@example.com", "owner-password-1")
                val salt = VaultCrypto.generateSalt()
                val passphrase = "correct horse battery staple"
                val fileBytes = "tài liệu bí mật".toByteArray(Charsets.UTF_8)
                val objectId = client.putObject(laptopToken, fileBytes)

                val manifest = VaultManifest(
                    updatedAt = now,
                    nodes = listOf(
                        VaultNode(
                            id = "folder-1",
                            parentId = null,
                            name = "Hồ sơ",
                            kind = VaultNode.KIND_FOLDER,
                            storage = "device",
                            createdAt = now,
                            updatedAt = now,
                        ),
                        VaultNode(
                            id = "file-1",
                            parentId = "folder-1",
                            name = "bí mật.txt",
                            kind = VaultNode.KIND_FILE,
                            size = fileBytes.size.toLong(),
                            mime = "text/plain",
                            objectId = objectId,
                            storage = "device",
                            encrypted = true,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    ),
                )
                val ciphertext = VaultCrypto.encryptManifest(manifest, passphrase, salt)
                assertEquals(
                    HttpStatusCode.OK,
                    client.pushManifest(laptopToken, revision = 0L, salt, ciphertext).status,
                )

                // Phone: Google login with the same verified email.
                val googleToken = client.googleLogin("owner@example.com")
                val me = parseJson(
                    client.get("/auth/me") { header(HttpHeaders.Authorization, "Bearer $googleToken") }
                        .bodyAsText(),
                )["user"]!!.jsonObject
                assertEquals("owner@example.com", me.string("email"))

                val state = parseJson(
                    client.get("/sync/state") { header(HttpHeaders.Authorization, "Bearer $googleToken") }
                        .bodyAsText(),
                )
                assertEquals(1L, state.long("revision"))
                assertEquals(Base64.getEncoder().encodeToString(salt), state.string("vaultSalt"))

                val pulled = client.get("/sync/manifest") {
                    header(HttpHeaders.Authorization, "Bearer $googleToken")
                }.readRawBytes()
                assertTrue(pulled.isNotEmpty())

                // Same passphrase decrypts; no passphrase or a wrong one does not.
                val decrypted = VaultCrypto.decryptManifest(pulled, passphrase, salt)
                assertEquals(manifest.nodes.map { it.id }.sorted(), decrypted.nodes.map { it.id }.sorted())
                assertFailsWith<Exception> { VaultCrypto.decryptManifest(pulled, "wrong passphrase", salt) }

                val objectBytes = client.get("/sync/objects/$objectId") {
                    header(HttpHeaders.Authorization, "Bearer $googleToken")
                }.readRawBytes()
                assertEquals(fileBytes.toList(), objectBytes.toList())
                assertTrue(String(objectBytes, Charsets.UTF_8).contains("bí mật"))

                // A different account sees nothing.
                val otherToken = client.registerToken("stranger@example.com", "stranger-password-1")
                val otherState = parseJson(
                    client.get("/sync/state") { header(HttpHeaders.Authorization, "Bearer $otherToken") }
                        .bodyAsText(),
                )
                assertEquals(0L, otherState.long("revision"))
                assertEquals(
                    HttpStatusCode.NotFound,
                    client.get("/sync/manifest") {
                        header(HttpHeaders.Authorization, "Bearer $otherToken")
                    }.status,
                )
            }
        }
    }

    private suspend fun HttpClient.putObject(token: String, bytes: ByteArray): String {
        val id = sha256(bytes)
        val response = put("/sync/objects/$id") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Application.OctetStream)
            setBody(bytes)
        }
        assertEquals(HttpStatusCode.OK, response.status)
        return id
    }

    private suspend fun HttpClient.pushManifest(
        token: String,
        revision: Long?,
        salt: ByteArray,
        body: ByteArray,
    ) = put("/sync/manifest") {
        header(HttpHeaders.Authorization, "Bearer $token")
        if (revision != null) header(HttpHeaders.IfMatch, "\"$revision\"")
        header("X-Vault-Salt", Base64.getEncoder().encodeToString(salt))
        contentType(ContentType.Application.OctetStream)
        setBody(body)
    }

    private suspend fun HttpClient.googleLogin(email: String): String {
        val verifier = "p".repeat(64)
        val response = postJson(
            "/auth/oauth/google",
            """{"code":"code-$email","codeVerifier":"$verifier","redirectUri":"delifyfiles://auth/callback","deviceName":"iPhone"}""",
        )
        assertEquals(HttpStatusCode.OK, response.status)
        return requireNotNull(parseJson(response.bodyAsText()).string("token"))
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
            server.createContext("/jwks.json") { exchange -> respond(exchange, jwks) }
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
