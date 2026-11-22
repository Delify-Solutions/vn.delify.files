package vn.delify.files.data.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.delify.files.data.LibraryFolder
import vn.delify.files.data.LibraryItem
import vn.delify.files.data.LibrarySource
import vn.delify.files.data.LibraryStore
import vn.delify.files.sync.VaultManifest
import vn.delify.files.sync.VaultMerger
import vn.delify.files.sync.VaultNode

class VaultMappingTest {
    private val root = LibraryFolder(
        id = LibraryStore.ROOT_ID,
        name = "Tệp",
        parentId = "",
        createdAt = 1_000,
    )

    private fun folder(id: String, name: String, parent: String = LibraryStore.ROOT_ID) =
        LibraryFolder(id = id, name = name, parentId = parent, createdAt = 2_000)

    private fun deviceItem(id: String, name: String, folderId: String = LibraryStore.ROOT_ID) =
        LibraryItem(
            id = id,
            folderId = folderId,
            name = name,
            source = LibrarySource.DEVICE,
            localPath = "/tmp/$name",
            size = 42,
            mime = "text/plain",
            addedAt = 3_000,
        )

    private fun remoteItem(id: String, name: String) = LibraryItem(
        id = id,
        folderId = LibraryStore.ROOT_ID,
        name = name,
        source = LibrarySource.S3,
        connectionId = "conn",
        remoteKey = "photos/$name",
        size = 7,
        mime = "image/jpeg",
        encrypted = true,
        addedAt = 4_000,
    )

    @Test
    fun `maps folders and device files into vault nodes`() {
        val manifest = VaultMapping.buildLocalManifest(
            folders = listOf(root, folder("f1", "Ảnh")),
            items = listOf(deviceItem("i1", "a.txt", "f1")),
            previous = VaultManifest(),
            objectIds = mapOf("i1" to "a".repeat(64)),
            now = 10_000,
        )

        val byId = manifest.nodes.associateBy { it.id }
        assertEquals(3, manifest.nodes.size)
        assertNull(byId.getValue(LibraryStore.ROOT_ID).parentId)
        assertEquals(LibraryStore.ROOT_ID, byId.getValue("f1").parentId)
        assertEquals(VaultNode.KIND_FOLDER, byId.getValue("f1").kind)

        val file = byId.getValue("i1")
        assertEquals(VaultNode.KIND_FILE, file.kind)
        assertEquals(VaultMapping.STORAGE_DEVICE, file.storage)
        assertEquals("a".repeat(64), file.objectId)
        assertTrue(file.encrypted)
        assertEquals(42, file.size)
    }

    @Test
    fun `remote metadata has no object id and keeps its storage kind`() {
        val manifest = VaultMapping.buildLocalManifest(
            folders = listOf(root),
            items = listOf(remoteItem("r1", "cat.jpg")),
            previous = VaultManifest(),
            objectIds = emptyMap(),
            now = 10_000,
        )
        val node = manifest.nodes.first { it.id == "r1" }
        assertEquals(VaultMapping.STORAGE_S3, node.storage)
        assertNull(node.objectId)
        assertTrue(node.encrypted)
        assertEquals("image/jpeg", node.mime)
    }

    @Test
    fun `vanished nodes become tombstones and stay tombstoned`() {
        val first = VaultMapping.buildLocalManifest(
            folders = listOf(root),
            items = listOf(deviceItem("i1", "a.txt"), deviceItem("i2", "b.txt")),
            previous = VaultManifest(),
            objectIds = mapOf("i1" to "1".repeat(64), "i2" to "2".repeat(64)),
            now = 10_000,
        )

        val second = VaultMapping.buildLocalManifest(
            folders = listOf(root),
            items = listOf(deviceItem("i1", "a.txt")),
            previous = first,
            objectIds = mapOf("i1" to "1".repeat(64)),
            now = 20_000,
        )

        val tombstone = second.nodes.first { it.id == "i2" }
        assertNotNull(tombstone.deletedAt)
        assertEquals(20_000L, tombstone.deletedAt)

        val third = VaultMapping.buildLocalManifest(
            folders = listOf(root),
            items = listOf(deviceItem("i1", "a.txt")),
            previous = second,
            objectIds = mapOf("i1" to "1".repeat(64)),
            now = 30_000,
        )
        assertEquals(tombstone, third.nodes.first { it.id == "i2" })
    }

    @Test
    fun `remote-only nodes are preserved instead of tombstoned`() {
        val base = VaultMapping.buildLocalManifest(
            folders = listOf(root),
            items = emptyList(),
            previous = VaultManifest(),
            objectIds = emptyMap(),
            now = 1_000,
        )
        val remote = VaultManifest(
            updatedAt = 2_000,
            nodes = listOf(
                VaultNode(
                    id = "r1",
                    parentId = LibraryStore.ROOT_ID,
                    name = "docs",
                    kind = VaultNode.KIND_FILE,
                    storage = VaultMapping.STORAGE_WEBDAV,
                    createdAt = 2_000,
                    updatedAt = 2_000,
                ),
            ),
        )
        val merged = VaultMerger().merge(base, remote)
        val rebuilt = VaultMapping.buildLocalManifest(
            folders = listOf(root),
            items = emptyList(),
            previous = merged,
            objectIds = emptyMap(),
            remoteOnly = setOf("r1"),
            now = 3_000,
        )
        val node = rebuilt.nodes.first { it.id == "r1" }
        assertNull(node.deletedAt)
        assertEquals(VaultMapping.STORAGE_WEBDAV, node.storage)
    }

    @Test
    fun `unchanged library produces a stable manifest`() {
        val folders = listOf(root, folder("f1", "Ảnh"))
        val items = listOf(deviceItem("i1", "a.txt", "f1"))
        val ids = mapOf("i1" to "a".repeat(64))
        val first = VaultMapping.buildLocalManifest(folders, items, VaultManifest(), ids, now = 10_000)
        val second = VaultMapping.buildLocalManifest(folders, items, first, ids, now = 99_000)

        assertTrue(VaultMapping.manifestsEqual(first, second))
        assertEquals(10_000L, second.updatedAt)
        assertEquals(first.nodes, second.nodes)
    }

    @Test
    fun `merge preserves nodes from both sides and mapping yields them`() {
        val local = VaultMapping.buildLocalManifest(
            folders = listOf(root, folder("f1", "Local")),
            items = listOf(deviceItem("i1", "a.txt", "f1")),
            previous = VaultManifest(),
            objectIds = mapOf("i1" to "a".repeat(64)),
            now = 10_000,
        )
        val remote = VaultManifest(
            updatedAt = 11_000,
            nodes = listOf(
                VaultNode(
                    id = "f2",
                    parentId = LibraryStore.ROOT_ID,
                    name = "Remote",
                    kind = VaultNode.KIND_FOLDER,
                    encrypted = false,
                    createdAt = 11_000,
                    updatedAt = 11_000,
                ),
                VaultNode(
                    id = "i2",
                    parentId = "f2",
                    name = "b.txt",
                    kind = VaultNode.KIND_FILE,
                    size = 42,
                    mime = "text/plain",
                    storage = VaultMapping.STORAGE_DEVICE,
                    objectId = "b".repeat(64),
                    createdAt = 11_000,
                    updatedAt = 11_000,
                ),
            ),
        )
        val merged = VaultMerger().merge(local, remote)
        val ids = merged.nodes.map { it.id }.toSet()
        assertEquals(setOf(LibraryStore.ROOT_ID, "f1", "f2", "i1", "i2"), ids)

        val rebuilt = VaultMapping.buildLocalManifest(
            folders = listOf(root, folder("f1", "Local"), folder("f2", "Remote")),
            items = listOf(deviceItem("i1", "a.txt", "f1"), deviceItem("i2", "b.txt", "f2")),
            previous = merged,
            objectIds = mapOf("i1" to "a".repeat(64), "i2" to "b".repeat(64)),
            now = 12_000,
        )
        assertTrue(VaultMapping.manifestsEqual(merged, rebuilt))
        assertFalse(rebuilt.nodes.any { it.deletedAt != null })
    }
}
