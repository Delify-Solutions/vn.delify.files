package vn.delify.files.desktop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.delify.files.crypto.EncFile
import vn.delify.files.data.Connection
import vn.delify.files.data.ProviderType
import vn.delify.files.data.RemoteEntry
import vn.delify.files.data.RemoteListing
import vn.delify.files.data.remote.RemoteClient
import java.io.File
import java.io.IOException

/** Exercises the desktop upload/download orchestration against an in-memory remote store. */
class RemoteSupportTest {
    private class InMemoryClient(override val connection: Connection) : RemoteClient {
        val objects = LinkedHashMap<String, ByteArray>()

        override fun list(prefix: String): RemoteListing {
            val entries = objects.keys
                .filter { it.startsWith(prefix) && it != prefix }
                .map { key ->
                    RemoteEntry(
                        key = key,
                        name = key.substringAfterLast('/'),
                        isDir = false,
                        size = objects.getValue(key).size.toLong(),
                        lastModified = 0L,
                    )
                }
            return RemoteListing(entries)
        }

        override fun head(key: String): Long =
            objects[key]?.size?.toLong() ?: throw IOException("missing $key")

        override fun getRange(key: String, start: Long, endInclusive: Long): ByteArray {
            val bytes = objects[key] ?: throw IOException("missing $key")
            if (start >= bytes.size) return ByteArray(0)
            val end = (endInclusive.toInt()).coerceAtMost(bytes.size - 1)
            return bytes.copyOfRange(start.toInt(), end + 1)
        }

        override fun put(file: File, key: String, sha256Hex: String?, onProgress: (Long) -> Unit) {
            objects[key] = file.readBytes()
            onProgress(file.length())
        }

        override fun delete(key: String) {
            objects.remove(key)
        }

        override fun mkdir(prefix: String) = Unit

        override fun test(log: (String) -> Unit): Boolean {
            log("ok")
            return true
        }

        override fun close() = Unit
    }

    private fun connection(encrypt: Boolean) = Connection(
        id = "test",
        name = "test",
        type = ProviderType.WEBDAV,
        endpoint = "https://example.invalid/dav",
        accessKey = "user",
        secretKey = "pass",
        encryptUploads = encrypt,
    )

    @Test
    fun encryptedUploadStoresEncAndMaterializeDecrypts() {
        val root = kotlin.io.path.createTempDirectory("delify-remote").toFile()
        try {
            val connection = connection(encrypt = true)
            val client = InMemoryClient(connection)
            val source = File(root, "photo.jpg").apply { writeText("ảnh thử nghiệm".repeat(100)) }

            var uploadBytes = 0L
            val key = RemoteSupport.upload(client, connection, source, "album/", "mã khoá") { done, _ ->
                uploadBytes = done
            }
            assertEquals("album/photo.jpg.enc", key)
            assertTrue(EncFile.isEncrypted(key))
            assertTrue("upload reports progress", uploadBytes > 0)
            val stored = client.objects.getValue(key)
            assertEquals("ZFEN", String(stored.copyOfRange(0, 4), Charsets.US_ASCII))

            val dest = File(root, "restored.jpg")
            RemoteSupport.materialize(client, key, stored.size.toLong(), dest, "mã khoá") { _, _ -> }
            assertArrayEquals(source.readBytes(), dest.readBytes())

            val cipher = RemoteSupport.readBytes(client, key, stored.size.toLong(), 8L * 1024 * 1024)
            assertTrue(cipher.isNotEmpty())
            assertEquals(source.readBytes().size, EncFile.decryptToBytes(client, key, "mã khoá").size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun plainUploadAndRangeDownloadRoundTrip() {
        val root = kotlin.io.path.createTempDirectory("delify-remote-plain").toFile()
        try {
            val connection = connection(encrypt = false)
            val client = InMemoryClient(connection)
            val source = File(root, "notes.txt").apply { writeText("hello world") }

            val key = RemoteSupport.upload(client, connection, source, "docs/", null) { _, _ -> }
            assertEquals("docs/notes.txt", key)
            assertFalse(EncFile.isEncrypted(key))

            val dest = File(root, "downloaded.txt")
            RemoteSupport.downloadToFile(client, key, source.length(), dest) { _, _ -> }
            assertEquals("hello world", dest.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deleteTreeRemovesEveryObjectUnderPrefix() {
        val connection = connection(encrypt = false)
        val client = InMemoryClient(connection)
        client.objects["a/one.txt"] = byteArrayOf(1)
        client.objects["a/two.txt"] = byteArrayOf(2)
        client.objects["b/keep.txt"] = byteArrayOf(3)
        val deleted = RemoteSupport.deleteTree(client, "a/")
        assertEquals(2, deleted)
        assertTrue(client.objects.keys.none { it.startsWith("a/") })
        assertTrue(client.objects.containsKey("b/keep.txt"))
    }
}
