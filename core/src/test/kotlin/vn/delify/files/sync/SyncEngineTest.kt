package vn.delify.files.sync

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

class SyncEngineTest {

    private lateinit var server: MockWebServer
    private lateinit var client: SyncApiClient
    private val crypto = VaultCrypto
    private val passphrase = "vault-passphrase"
    private val salt = ByteArray(16) { (it * 13 + 5).toByte() }
    private val jsonFormat = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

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
    fun pullsMergesUploadsPendingObjectsAndPushes() = runBlocking {
        val remote = VaultManifest(updatedAt = 100, nodes = listOf(folder("folder", updatedAt = 100)))
        server.enqueue(stateResponse(3, salt))
        server.enqueue(manifestResponse(remote, revision = 3))

        val payload = "object-ciphertext".toByteArray()
        val objectId = sha256Hex(payload)
        server.enqueue(jsonResponse("""{"id":"$objectId","size":${payload.size}}"""))
        server.enqueue(jsonResponse("""{"revision":4}"""))

        val local = VaultManifest(
            updatedAt = 200,
            nodes = listOf(file("file", parentId = "folder", updatedAt = 200, objectId = objectId)),
        )
        val engine = SyncEngine(client, crypto, passphrase, now = { 1_000L })

        val result = engine.sync(local, mapOf(objectId to payload))

        assertEquals(4, result.revision)
        assertEquals(1_000L, result.manifest.updatedAt)
        assertEquals(listOf("file", "folder"), result.manifest.nodes.map { it.id })

        assertEquals("/sync/state", take().path)

        val pull = take()
        assertEquals("GET", pull.method)
        assertEquals("/sync/manifest", pull.path)

        val objectPut = take()
        assertEquals("PUT", objectPut.method)
        assertEquals("/sync/objects/$objectId", objectPut.path)
        assertArrayEquals(payload, objectPut.body.readByteArray())

        val manifestPut = take()
        assertEquals("PUT", manifestPut.method)
        assertEquals("/sync/manifest", manifestPut.path)
        assertEquals("\"3\"", manifestPut.getHeader("If-Match"))
        assertEquals(Base64.getEncoder().encodeToString(salt), manifestPut.getHeader("X-Vault-Salt"))
        val pushed = crypto.decryptManifest(manifestPut.body.readByteArray(), passphrase, salt)
        assertEquals(listOf("file", "folder"), pushed.nodes.map { it.id })
    }

    @Test
    fun conflictPullsNewRevisionMergesAndRetriesPush() = runBlocking {
        val firstRemote = VaultManifest(updatedAt = 100, nodes = listOf(file("a", updatedAt = 100)))
        val secondRemote = VaultManifest(updatedAt = 200, nodes = listOf(file("b", updatedAt = 200)))
        server.enqueue(stateResponse(1, salt))
        server.enqueue(manifestResponse(firstRemote, revision = 1))
        server.enqueue(jsonResponse("""{"error":"revision_conflict","revision":2}""").setResponseCode(409))
        server.enqueue(manifestResponse(secondRemote, revision = 2))
        server.enqueue(jsonResponse("""{"revision":3}"""))

        val local = VaultManifest(updatedAt = 300, nodes = listOf(file("c", updatedAt = 300)))
        val engine = SyncEngine(client, crypto, passphrase, now = { 400L })

        val result = engine.sync(local)

        assertEquals(3, result.revision)
        assertEquals(listOf("a", "b", "c"), result.manifest.nodes.map { it.id })

        assertEquals("/sync/state", take().path)
        assertEquals("/sync/manifest", take().path)

        val firstPush = take()
        assertEquals("PUT", firstPush.method)
        assertEquals("\"1\"", firstPush.getHeader("If-Match"))

        assertEquals("/sync/manifest", take().path)

        val secondPush = take()
        assertEquals("PUT", secondPush.method)
        assertEquals("\"2\"", secondPush.getHeader("If-Match"))
        val pushed = crypto.decryptManifest(secondPush.body.readByteArray(), passphrase, salt)
        assertEquals(listOf("a", "b", "c"), pushed.nodes.map { it.id })
    }

    @Test
    fun givesUpAfterThreeConflictRetries() = runBlocking {
        val empty = VaultManifest(updatedAt = 1)
        server.enqueue(stateResponse(1, salt))
        server.enqueue(manifestResponse(empty, revision = 1))
        for (attempt in 0 until 4) {
            server.enqueue(
                jsonResponse("""{"error":"revision_conflict","revision":${attempt + 2}}""")
                    .setResponseCode(409),
            )
            if (attempt < 3) {
                server.enqueue(manifestResponse(empty, revision = (attempt + 2).toLong()))
            }
        }

        val engine = SyncEngine(client, crypto, passphrase)
        val error = assertThrows(SyncHttpException::class.java) {
            runBlocking { engine.sync(VaultManifest()) }
        }

        assertEquals(409, error.status)
        assertEquals(5L, error.revision ?: -1L)
        assertEquals(9, server.requestCount)
    }

    @Test
    fun firstPushGeneratesAndSendsVaultSalt() = runBlocking {
        server.enqueue(stateResponse(0, salt = null))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(jsonResponse("""{"revision":1}"""))

        val engine = SyncEngine(client, crypto, passphrase, now = { 555L })
        val result = engine.sync(VaultManifest())

        assertEquals(1, result.revision)
        assertEquals(555L, result.manifest.updatedAt)

        assertEquals("/sync/state", take().path)
        assertEquals("/sync/manifest", take().path)

        val push = take()
        assertEquals("PUT", push.method)
        assertEquals("\"0\"", push.getHeader("If-Match"))
        val usedSalt = Base64.getDecoder().decode(push.getHeader("X-Vault-Salt"))
        assertEquals(VaultCrypto.SALT_SIZE, usedSalt.size)
        val pushed = crypto.decryptManifest(push.body.readByteArray(), passphrase, usedSalt)
        assertEquals(emptyList<VaultNode>(), pushed.nodes)
    }

    private fun stateResponse(revision: Long, salt: ByteArray?): MockResponse {
        val body = jsonFormat.encodeToString(
            SyncState.serializer(),
            SyncState(
                revision = revision,
                vaultSalt = salt?.let { Base64.getEncoder().encodeToString(it) },
                quotaBytes = 1_000_000,
            ),
        )
        return jsonResponse(body)
    }

    private fun manifestResponse(manifest: VaultManifest, revision: Long): MockResponse {
        val encrypted = crypto.encryptManifest(manifest, passphrase, salt)
        return MockResponse()
            .setBody(Buffer().write(encrypted))
            .addHeader("ETag", "\"$revision\"")
    }

    private fun jsonResponse(body: String): MockResponse =
        MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun take() = server.takeRequest(5, TimeUnit.SECONDS) ?: error("no request recorded")

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun file(
        id: String,
        parentId: String? = null,
        updatedAt: Long,
        objectId: String? = null,
    ) = VaultNode(
        id = id,
        parentId = parentId,
        name = "$id.txt",
        kind = VaultNode.KIND_FILE,
        size = 12,
        mime = "text/plain",
        objectId = objectId,
        updatedAt = updatedAt,
    )

    private fun folder(id: String, updatedAt: Long) = VaultNode(
        id = id,
        name = id,
        kind = VaultNode.KIND_FOLDER,
        updatedAt = updatedAt,
    )
}
