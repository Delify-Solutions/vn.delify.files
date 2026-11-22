package vn.delify.files.server

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

const val TEST_SECRET = "test-jwt-secret-that-is-long-enough-0123456789"

fun testConfig(
    dataDir: Path,
    quotaBytes: Long = ServerConfig.DEFAULT_QUOTA_BYTES,
    providers: Map<String, OAuthProviderConfig> = emptyMap(),
): ServerConfig = ServerConfig(
    port = 8787,
    host = "127.0.0.1",
    dataDir = dataDir,
    jwtSecret = TEST_SECRET,
    quotaBytes = quotaBytes,
    publicUrl = null,
    oauthRedirectUris = listOf(
        "delifyfiles://auth/callback",
        "http://127.0.0.1:8787/auth/callback",
    ),
    providers = providers,
)

fun fakeProvider(
    id: String = "google",
    clientId: String = "test-client-id.apps.googleusercontent.com",
    clientSecret: String = "test-client-secret-value",
): OAuthProviderConfig = OAuthProviderConfig(
    id = id,
    kind = when (id) {
        "microsoft" -> ProviderKind.MICROSOFT
        "discord" -> ProviderKind.DISCORD
        "telegram" -> ProviderKind.TELEGRAM
        else -> ProviderKind.GOOGLE
    },
    displayName = id.replaceFirstChar { it.uppercase() },
    clientId = clientId,
    clientSecret = clientSecret,
    authorizationEndpoint = "https://example.invalid/authorize",
    tokenEndpoint = "https://example.invalid/token",
    scopes = listOf("openid", "email", "profile"),
    jwksUri = "https://example.invalid/jwks.json",
    issuer = "https://example.invalid",
)

/**
 * Runs the real application module against a temporary data directory and removes the
 * directory afterwards.
 */
fun serverTest(
    quotaBytes: Long = ServerConfig.DEFAULT_QUOTA_BYTES,
    providers: Map<String, OAuthProviderConfig> = emptyMap(),
    block: suspend (HttpClient) -> Unit,
) = testApplication {
    val dir = Files.createTempDirectory("delify-server-test")
    try {
        application { module(testConfig(dir, quotaBytes, providers)) }
        block(createClient { })
    } finally {
        dir.toFile().deleteRecursively()
    }
}

fun parseJson(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

fun JsonObject.string(name: String): String? =
    this[name]?.jsonPrimitive?.content

fun JsonObject.long(name: String): Long? =
    this[name]?.jsonPrimitive?.content?.toLongOrNull()

suspend fun HttpClient.postJson(path: String, body: String) = post(path) {
    contentType(ContentType.Application.Json)
    setBody(body)
}

suspend fun HttpClient.register(
    email: String = "user@example.com",
    password: String = "correct horse battery",
): JsonObject {
    val response = postJson(
        "/auth/register",
        """{"email":"$email","password":"$password","deviceName":"test-device"}""",
    )
    check(response.status == HttpStatusCode.OK) {
        "register failed: ${response.status} ${response.bodyAsText()}"
    }
    return parseJson(response.bodyAsText())
}

suspend fun HttpClient.registerToken(
    email: String = "user@example.com",
    password: String = "correct horse battery",
): String = register(email, password).string("token")
    ?: error("register response did not include a token")

fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
