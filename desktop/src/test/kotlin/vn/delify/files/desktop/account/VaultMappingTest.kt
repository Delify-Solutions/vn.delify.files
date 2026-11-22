package vn.delify.files.desktop.account

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.delify.files.sync.VaultManifest
import vn.delify.files.sync.VaultNode
import java.io.File
import java.nio.file.Files

class VaultMappingTest {
    private val root: File = kotlin.io.path.createTempDirectory("delify-vault-map").toFile()

    @After
    fun cleanup() {
        root.deleteRecursively()
    }

    private fun write(relative: String, content: String, mtime: Long = 1_700_000_000_000L): File {
        val file = File(root, relative)
        file.parentFile?.mkdirs()
        file.writeText(content)
        file.setLastModified(mtime)
        return file
    }

    @Test
    fun scanMapsFoldersAndFilesAndReusesIds() {
        val note = write("Demo/note.txt", "xin chào")
        val readme = write("readme.md", "# Delify")
        val now = 1_720_000_000_000L

        val first = VaultMapping.scan(root, previous = null, refs = emptyMap(), now = now)
        assertEquals(3, first.manifest.nodes.size)
        assertEquals(2, first.uploads.size)

        val folder = first.manifest.nodes.single { it.kind == VaultNode.KIND_FOLDER }
        assertEquals("Demo", folder.name)
        assertNull(folder.parentId)
        val noteNode = first.manifest.nodes.single { it.name == "note.txt" }
        assertEquals(folder.id, noteNode.parentId)
        assertEquals(VaultNode.KIND_FILE, noteNode.kind)
        assertEquals("text/plain", noteNode.mime)
        assertEquals(note.length(), noteNode.size)
        assertEquals(VaultMapping.STORAGE_SYNC, noteNode.storage)
        assertTrue(noteNode.encrypted)
        assertNull(noteNode.objectId)

        val objectIds = mapOf(
            noteNode.id to "a".repeat(64),
            first.manifest.nodes.single { it.name == "readme.md" }.id to "b".repeat(64),
        )
        val withObjects = VaultMapping.applyObjectIds(first, objectIds, now + 1)
        assertEquals("a".repeat(64), withObjects.nodes.single { it.name == "note.txt" }.objectId)

        val refs = mapOf(
            noteNode.id to LocalObjectRef("a".repeat(64), note.length(), note.lastModified()),
            first.manifest.nodes.single { it.name == "readme.md" }.id to
                LocalObjectRef("b".repeat(64), readme.length(), readme.lastModified()),
        )
        val second = VaultMapping.scan(root, withObjects, refs, now = now + 5)
        assertTrue("unchanged files are not re-uploaded", second.uploads.isEmpty())
        assertEquals(
            first.manifest.nodes.map { it.id }.toSet(),
            second.manifest.nodes.map { it.id }.toSet(),
        )
        assertTrue(VaultMapping.manifestsEqual(second.manifest, withObjects))
    }

    @Test
    fun deletedFileBecomesTombstone() {
        val note = write("Demo/note.txt", "hello")
        val first = VaultMapping.scan(root, null, emptyMap(), now = 1000)
        val noteNode = first.manifest.nodes.single { it.name == "note.txt" }
        val readme = write("readme.md", "keep")
        assertTrue(note.delete())
        val second = VaultMapping.scan(root, first.manifest, emptyMap(), now = 2000)
        assertFalse(note.exists())

        val tombstone = second.manifest.nodes.single { it.id == noteNode.id }
        assertNotNull(tombstone.deletedAt)
        assertEquals(2000L, tombstone.deletedAt)
        val kept = second.manifest.nodes.single { it.name == "readme.md" }
        assertNull(kept.deletedAt)
        assertTrue(second.uploads.any { it.file == readme })
    }

    @Test
    fun preservesForeignStorageNodesAndFolderAncestors() {
        val remoteFile = VaultNode(
            id = "remote-1",
            parentId = "folder-1",
            name = "cloud.bin",
            kind = VaultNode.KIND_FILE,
            storage = "s3",
            encrypted = false,
            size = 12,
            objectId = "c".repeat(64),
            createdAt = 10,
            updatedAt = 10,
        )
        val folder = VaultNode(
            id = "folder-1",
            name = "Album",
            kind = VaultNode.KIND_FOLDER,
            storage = VaultMapping.STORAGE_SYNC,
            encrypted = false,
            createdAt = 10,
            updatedAt = 10,
        )
        val previous = VaultManifest(updatedAt = 10, nodes = listOf(folder, remoteFile))

        val scan = VaultMapping.scan(root, previous, emptyMap(), now = 5000)
        val preservedFolder = scan.manifest.nodes.single { it.id == folder.id }
        assertNull("folder with foreign child stays live", preservedFolder.deletedAt)
        val preserved = scan.manifest.nodes.single { it.id == remoteFile.id }
        assertNull(preserved.deletedAt)
        assertEquals("s3", preserved.storage)
    }

    @Test
    fun preserveMissingKeepsPreviousNodesForAFolderMove() {
        write("Demo/note.txt", "hello")
        val first = VaultMapping.scan(root, null, emptyMap(), now = 1000)
        root.deleteRecursively()
        root.mkdirs()

        val moved = VaultMapping.scan(
            root = root,
            previous = first.manifest,
            refs = emptyMap(),
            preserveMissing = true,
            now = 2000,
        )
        assertTrue(moved.manifest.nodes.all { it.deletedAt == null })
        assertEquals(first.manifest.nodes.size, moved.manifest.nodes.size)
    }

    @Test
    fun pathResolutionRejectsTraversalAndSanitizesSegments() {
        assertNull(VaultMapping.resolve(root, "../escape.txt"))
        assertNull(VaultMapping.resolve(root, "Demo/../../escape.txt"))
        assertEquals("_", VaultMapping.safeSegment(".."))
        assertEquals("a_b", VaultMapping.safeSegment("a/b"))
        val file = VaultMapping.resolve(root, "Demo/note.txt")
        assertNotNull(file)
        assertTrue(file!!.absolutePath.startsWith(root.absolutePath))
    }

    @Test
    fun symlinksAreIgnored() {
        val note = write("note.txt", "plain")
        val link = File(root, "link.txt")
        try {
            Files.createSymbolicLink(link.toPath(), note.toPath())
        } catch (t: Throwable) {
            return
        }
        val scan = VaultMapping.scan(root, null, emptyMap(), now = 1000)
        assertTrue(scan.manifest.nodes.none { it.name == "link.txt" })
        assertEquals(1, scan.manifest.nodes.size)
    }
}
