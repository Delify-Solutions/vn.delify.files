package vn.delify.files.server

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SyncTest {
    private fun salt(seed: Int): String =
        Base64.getEncoder().encodeToString(ByteArray(16) { seed.toByte() })

    private suspend fun HttpClient.pushManifest(
        token: String,
        revision: Long?,
        salt: String,
        body: ByteArray,
    ): HttpResponse = put("/sync/manifest") {
        header(HttpHeaders.Authorization, "Bearer $token")
        if (revision != null) header(HttpHeaders.IfMatch, "\"$revision\"")
        header("X-Vault-Salt", salt)
        contentType(ContentType.Application.OctetStream)
        setBody(body)
    }

    private suspend fun HttpClient.putObject(
        token: String,
        id: String,
        body: ByteArray,
    ): HttpResponse = put("/sync/objects/$id") {
        header(HttpHeaders.Authorization, "Bearer $token")
        contentType(ContentType.Application.OctetStream)
        setBody(body)
    }

    @Test
    fun stateDefaults() = serverTest { client ->
        val token = client.registerToken("state@example.com")
        val response = client.get("/sync/state") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val body = parseJson(response.bodyAsText())
        assertEquals(0L, body.long("revision"))
        assertTrue(body["vaultSalt"] is JsonNull)
        assertEquals(0L, body.long("updatedAt"))
        assertEquals(ServerConfig.DEFAULT_QUOTA_BYTES, body.long("quotaBytes"))
        assertEquals(0L, body.long("usedBytes"))
    }

    @Test
    fun manifestRevisionAndImmutableSalt() = serverTest { client ->
        val token = client.registerToken("manifest@example.com")
        val saltA = salt(1)
        val saltB = salt(2)

        val first = client.pushManifest(token, 0, saltA, "first".toByteArray())
        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(1L, parseJson(first.bodyAsText()).long("revision"))

        val fetched = client.get("/sync/manifest") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, fetched.status)
        assertContentEquals("first".toByteArray(), fetched.readRawBytes())
        assertEquals("\"1\"", fetched.headers[HttpHeaders.ETag])

        val stale = client.pushManifest(token, 0, saltA, "stale".toByteArray())
        assertEquals(HttpStatusCode.Conflict, stale.status)
        assertEquals(1L, parseJson(stale.bodyAsText()).long("revision"))

        val wrongSalt = client.pushManifest(token, 1, saltB, "bad-salt".toByteArray())
        assertEquals(HttpStatusCode.Conflict, wrongSalt.status)
        val wrongSaltBody = parseJson(wrongSalt.bodyAsText())
        assertEquals("vault_salt_mismatch", wrongSaltBody.string("error"))
        assertEquals(1L, wrongSaltBody.long("revision"))

        val state = client.get("/sync/state") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        val stateBody = parseJson(state.bodyAsText())
        assertEquals(saltA, stateBody.string("vaultSalt"))
        assertEquals(1L, stateBody.long("revision"))

        val second = client.pushManifest(token, 1, saltA, "second".toByteArray())
        assertEquals(HttpStatusCode.OK, second.status)
        assertEquals(2L, parseJson(second.bodyAsText()).long("revision"))

        val missingIfMatch = client.put("/sync/manifest") {
            header(HttpHeaders.Authorization, "Bearer $token")
            header("X-Vault-Salt", saltA)
            setBody("no-header".toByteArray())
        }
        assertEquals(HttpStatusCode.fromValue(428), missingIfMatch.status)
    }

    @Test
    fun objectRoundTripAndHashMismatch() = serverTest { client ->
        val token = client.registerToken("objects@example.com")
        val bytes = "encrypted-object-payload".toByteArray()
        val id = sha256(bytes)

        val uploaded = client.putObject(token, id, bytes)
        assertEquals(HttpStatusCode.OK, uploaded.status)
        val uploadBody = parseJson(uploaded.bodyAsText())
        assertEquals(id, uploadBody.string("id"))
        assertEquals(bytes.size.toLong(), uploadBody.long("size"))

        val downloaded = client.get("/sync/objects/$id") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, downloaded.status)
        assertContentEquals(bytes, downloaded.readRawBytes())

        val mismatchedId = sha256("something else".toByteArray())
        val mismatch = client.putObject(token, mismatchedId, bytes)
        assertEquals(HttpStatusCode.BadRequest, mismatch.status)
        assertEquals("hash_mismatch", parseJson(mismatch.bodyAsText()).string("error"))

        val invalidId = client.putObject(token, "not-a-sha256", bytes)
        assertEquals(HttpStatusCode.BadRequest, invalidId.status)

        val uppercaseId = client.putObject(token, id.uppercase(), bytes)
        assertEquals(HttpStatusCode.BadRequest, uppercaseId.status)

        val traversal = client.putObject(token, "..%2F..%2Fetc%2Fpasswd", bytes)
        assertTrue(
            traversal.status == HttpStatusCode.BadRequest ||
                traversal.status == HttpStatusCode.NotFound,
            "path traversal should be rejected, got ${traversal.status}",
        )

        val missing = client.get("/sync/objects/${sha256("absent".toByteArray())}") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.NotFound, missing.status)
    }

    @Test
    fun quotaEnforced() = serverTest(quotaBytes = 10) { client ->
        val token = client.registerToken("quota@example.com")

        val tooLarge = "0123456789A".toByteArray()
        val rejected = client.putObject(token, sha256(tooLarge), tooLarge)
        assertEquals(HttpStatusCode.PayloadTooLarge, rejected.status)

        val fits = "0123456789".toByteArray()
        val accepted = client.putObject(token, sha256(fits), fits)
        assertEquals(HttpStatusCode.OK, accepted.status)

        val extra = "x".toByteArray()
        val overQuota = client.putObject(token, sha256(extra), extra)
        assertEquals(HttpStatusCode.PayloadTooLarge, overQuota.status)
        assertEquals("quota_exceeded", parseJson(overQuota.bodyAsText()).string("error"))

        val state = client.get("/sync/state") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(10L, parseJson(state.bodyAsText()).long("usedBytes"))
    }

    @Test
    fun objectDataIsScopedToAccount() = serverTest { client ->
        val firstToken = client.registerToken("first@example.com")
        val secondToken = client.registerToken("second@example.com")
        val bytes = "private-ciphertext".toByteArray()
        val id = sha256(bytes)

        assertEquals(HttpStatusCode.OK, client.putObject(firstToken, id, bytes).status)

        val otherAccount = client.get("/sync/objects/$id") {
            header(HttpHeaders.Authorization, "Bearer $secondToken")
        }
        assertEquals(HttpStatusCode.NotFound, otherAccount.status)
    }
}

