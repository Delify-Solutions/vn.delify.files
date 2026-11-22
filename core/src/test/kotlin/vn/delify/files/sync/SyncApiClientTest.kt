package vn.delify.files.sync

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

class SyncApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: SyncApiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = SyncApiClient(server.url("/").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun registerAndLoginRememberTokenAndSendCredentials() = runBlocking {
        server.enqueue(json("""{"token":"jwt-register","user":{"id":"u1","email":"a@b.c","deviceName":"Pixel"}}"""))
        val registered = client.register("a@b.c", "secret", "Pixel")

        assertEquals("jwt-register", registered.token)
        assertEquals("u1", registered.user.id)
        assertEquals("jwt-register", client.token)

        val registerRequest = take()
        assertEquals("POST", registerRequest.method)
        assertEquals("/auth/register", registerRequest.path)
        val registerBody = Json.parseToJsonElement(registerRequest.body.readUtf8()).jsonObject
        assertEquals("a@b.c", registerBody["email"]!!.jsonPrimitive.content)
        assertEquals("secret", registerBody["password"]!!.jsonPrimitive.content)
        assertEquals("Pixel", registerBody["deviceName"]!!.jsonPrimitive.content)

        server.enqueue(json("""{"token":"jwt-login","user":{"id":"u1","email":"a@b.c"}}"""))
        val loggedIn = client.login("a@b.c", "secret", "Pixel")

        assertEquals("jwt-login", loggedIn.token)
        assertEquals("jwt-login", client.token)
        assertEquals("/auth/login", take().path)
    }

    @Test
    fun providersArePublicAndMeUsesBearerToken() = runBlocking {
        server.enqueue(
            json(
                """{"providers":[{"id":"google","displayName":"Google","clientId":"cid",""" +
                    """"authorizationEndpoint":"https://accounts.google.com/o/oauth2/v2/auth",""" +
                    """"scopes":["openid","email"],"redirectUris":["delifyfiles://auth/callback"],""" +
                    """"extraParams":{"prompt":"consent"}}]}""",
            ),
        )
        val providers = client.providers()

        assertEquals(1, providers.size)
        assertEquals("google", providers.single().id)
        assertEquals(listOf("openid", "email"), providers.single().scopes)
        assertEquals("consent", providers.single().extraParams["prompt"])
        val providerRequest = take()
        assertEquals("/auth/providers", providerRequest.path)
        assertNull(providerRequest.getHeader("Authorization"))

        client.token = "jwt-me"
        server.enqueue(json("""{"user":{"id":"u1","email":"a@b.c"}}"""))
        val me = client.me()

        assertEquals("u1", me.id)
        val meRequest = take()
        assertEquals("/auth/me", meRequest.path)
        assertEquals("Bearer jwt-me", meRequest.getHeader("Authorization"))
    }

    @Test
    fun oauthSendsPkceVerifierAndRemembersToken() = runBlocking {
        server.enqueue(json("""{"token":"jwt-oauth","user":{"id":"u2","email":"o@auth"}}"""))
        val result = client.oauth(
            provider = "google",
            code = "auth-code",
            codeVerifier = "a".repeat(64),
            redirectUri = "delifyfiles://auth/callback",
            deviceName = "MacBook",
        )

        assertEquals("jwt-oauth", result.token)
        assertEquals("jwt-oauth", client.token)

        val request = take()
        assertEquals("/auth/oauth/google", request.path)
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("auth-code", body["code"]!!.jsonPrimitive.content)
        assertEquals("a".repeat(64), body["codeVerifier"]!!.jsonPrimitive.content)
        assertEquals("delifyfiles://auth/callback", body["redirectUri"]!!.jsonPrimitive.content)
        assertEquals("MacBook", body["deviceName"]!!.jsonPrimitive.content)
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun stateAndManifestParseRevisionAndHandleFirstPush() = runBlocking {
        client.token = "jwt"
        server.enqueue(
            json(
                """{"revision":7,"vaultSalt":"c2FsdHktc2FsdA==","updatedAt":123,""" +
                    """"quotaBytes":1000,"usedBytes":10}""",
            ),
        )

        val state = client.state()
        assertEquals(7, state.revision)
        assertEquals("c2FsdHktc2FsdA==", state.vaultSalt)
        assertEquals(1000, state.quotaBytes)
        assertEquals(10, state.usedBytes)
        val stateRequest = take()
        assertEquals("/sync/state", stateRequest.path)
        assertEquals("Bearer jwt", stateRequest.getHeader("Authorization"))

        val ciphertext = byteArrayOf(1, 2, 3, 4)
        server.enqueue(
            MockResponse()
                .setBody(Buffer().write(ciphertext))
                .addHeader("ETag", "\"7\""),
        )
        val manifest = client.getManifest()
        assertArrayEquals(ciphertext, manifest)
        val manifestRequest = take()
        assertEquals("/sync/manifest", manifestRequest.path)
        assertEquals("Bearer jwt", manifestRequest.getHeader("Authorization"))

        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue(client.getManifest().isEmpty())
    }

    @Test
    fun putManifestSendsIfMatchAndSurfacesConflictRevision() = runBlocking {
        val salt = Base64.getEncoder().encodeToString(ByteArray(16) { it.toByte() })
        val bytes = byteArrayOf(9, 8, 7)
        server.enqueue(json("""{"revision":8}"""))

        val revision = client.putManifest(bytes, expectedRevision = 7, vaultSalt = salt)
        assertEquals(8, revision)

        val push = take()
        assertEquals("PUT", push.method)
        assertEquals("/sync/manifest", push.path)
        assertEquals("\"7\"", push.getHeader("If-Match"))
        assertEquals(salt, push.getHeader("X-Vault-Salt"))
        assertTrue(push.getHeader("Content-Type")!!.startsWith("application/octet-stream"))
        assertArrayEquals(bytes, push.body.readByteArray())

        server.enqueue(json("""{"error":"revision_conflict","revision":9}""").setResponseCode(409))
        val conflict = assertThrows(SyncHttpException::class.java) {
            runBlocking { client.putManifest(bytes, expectedRevision = 7, vaultSalt = salt) }
        }
        assertEquals(409, conflict.status)
        assertEquals(9L, conflict.revision ?: -1L)
        assertEquals("revision_conflict", conflict.code)
    }

    @Test
    fun objectsAreContentAddressedAndDownloadedVerbatim() = runBlocking {
        val payload = "encrypted-blob".toByteArray()
        val id = sha256Hex(payload)
        client.token = "jwt"

        server.enqueue(json("""{"id":"$id","size":${payload.size}}"""))
        val returnedId = client.putObject(payload)

        assertEquals(id, returnedId)
        val put = take()
        assertEquals("PUT", put.method)
        assertEquals("/sync/objects/$id", put.path)
        assertEquals("Bearer jwt", put.getHeader("Authorization"))
        assertArrayEquals(payload, put.body.readByteArray())

        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        assertArrayEquals(payload, client.getObject(id))
        assertEquals("/sync/objects/$id", take().path)
    }

    @Test
    fun errorStatusIsReportedWithCodeAndMessage() = runBlocking {
        server.enqueue(
            json("""{"code":"unauthorized","message":"token expired"}""").setResponseCode(401),
        )

        val error = assertThrows(SyncHttpException::class.java) {
            runBlocking { client.state() }
        }
        assertEquals(401, error.status)
        assertEquals("unauthorized", error.code)
        assertEquals("token expired", error.message)
    }

    private fun json(body: String): MockResponse =
        MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun take() = server.takeRequest(5, TimeUnit.SECONDS) ?: error("no request recorded")

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}
