package vn.delify.files.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.delify.files.data.Connection
import vn.delify.files.data.ProviderType
import java.io.File

class ConnectionsJsonTest {
    private val sample = StoredConnection(
        connection = Connection(
            id = "abc",
            name = "R2 production",
            type = ProviderType.S3,
            endpoint = "https://account.r2.cloudflarestorage.com",
            bucket = "backups",
            accessKey = "AKIA-TEST",
            secretKey = "secret-test",
            sessionToken = "",
            region = "auto",
            basePath = "daily",
            pathStyle = false,
            encryptUploads = true,
        ),
        presetId = "cloudflare_r2",
    )

    @Test
    fun roundTripPreservesEveryField() {
        val decoded = ConnectionsJson.decode(ConnectionsJson.encode(listOf(sample)))
        assertEquals(1, decoded.size)
        assertEquals(sample, decoded.single())
    }

    @Test
    fun emptyAndMissingArraysAreTolerated() {
        assertTrue(ConnectionsJson.decode("").isEmpty())
        assertTrue(ConnectionsJson.decode("{}").isEmpty())
        assertEquals(0, ConnectionsJson.decode("""{"version":1,"connections":[]}""").size)
    }

    @Test
    fun infersPresetFromEndpointWhenMissing() {
        val endpoint = vn.delify.files.data.StoragePresets.byId("cloudflare_r2")!!.endpoint
        val raw = """{"version":1,"connections":[{"id":"x","name":"R2","type":"S3",
            "endpoint":"$endpoint","bucket":"b"}]}"""
        val decoded = ConnectionsJson.decode(raw).single()
        assertEquals("cloudflare_r2", decoded.presetId)
    }

    @Test
    fun inferFallsBackToCustomType() {
        val connection = Connection(id = "x", name = "x", type = ProviderType.WEBDAV, endpoint = "https://host/dav")
        assertEquals("webdav_custom", ConnectionsJson.inferPresetId(connection))
        val s3 = Connection(id = "y", name = "y", type = ProviderType.S3, endpoint = "https://host")
        assertEquals("s3_custom", ConnectionsJson.inferPresetId(s3))
    }

    @Test
    fun repositoryPersistsAndDeletes() {
        val dir = kotlin.io.path.createTempDirectory("delify-store").toFile()
        try {
            val file = File(dir, "connections.json")
            val repo = ConnectionsRepository(file)
            assertNull(repo.save(sample))
            assertTrue(file.isFile)
            assertEquals("secret-test", file.readText().let { ConnectionsJson.decode(it).single().connection.secretKey })

            val reloaded = ConnectionsRepository(file)
            assertEquals(sample, reloaded.get("abc"))
            assertNull(reloaded.delete("abc"))
            assertTrue(ConnectionsRepository(file).items.value.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
