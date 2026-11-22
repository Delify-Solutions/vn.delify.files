package vn.delify.files.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VaultMergerTest {

    private val merger = VaultMerger()

    @Test
    fun unionsNodesAndSortsById() {
        val local = manifest(10, node("b", updatedAt = 1), node("a", updatedAt = 1))
        val remote = manifest(20, node("c", updatedAt = 1))

        val merged = merger.merge(local, remote)

        assertEquals(listOf("a", "b", "c"), merged.nodes.map { it.id })
        assertEquals(20, merged.updatedAt)
        assertEquals(1, merged.version)
    }

    @Test
    fun newestUpdatedAtWinsRegardlessOfArgumentOrder() {
        val local = manifest(1, node("n", name = "new", updatedAt = 20))
        val remote = manifest(1, node("n", name = "old", updatedAt = 10))

        assertEquals("new", merger.merge(local, remote).nodes.single().name)
        assertEquals("new", merger.merge(remote, local).nodes.single().name)
    }

    @Test
    fun tombstoneWinsOverOlderLiveChange() {
        val live = node("n", updatedAt = 5, deletedAt = null)
        val tombstone = node("n", updatedAt = 10, deletedAt = 10)

        val merged = merger.merge(manifest(1, live), manifest(1, tombstone))
        assertNotNull(merged.nodes.single().deletedAt)
        assertEquals(10L, merged.nodes.single().deletedAt)

        val reversed = merger.merge(manifest(1, tombstone), manifest(1, live))
        assertNotNull(reversed.nodes.single().deletedAt)
    }

    @Test
    fun newerLiveChangeBeatsOlderTombstone() {
        val tombstone = node("n", updatedAt = 5, deletedAt = 5)
        val live = node("n", updatedAt = 50, deletedAt = null)

        val merged = merger.merge(manifest(1, tombstone), manifest(1, live))
        assertNull(merged.nodes.single().deletedAt)
        assertEquals(50, merged.nodes.single().updatedAt)
    }

    @Test
    fun tombstoneWinsTimestampTie() {
        val live = node("n", updatedAt = 10, deletedAt = null)
        val tombstone = node("n", updatedAt = 10, deletedAt = 10)

        assertNotNull(merger.merge(manifest(1, live), manifest(1, tombstone)).nodes.single().deletedAt)
        assertNotNull(merger.merge(manifest(1, tombstone), manifest(1, live)).nodes.single().deletedAt)
    }

    @Test
    fun equalTimestampsAreDeterministicAcrossArgumentOrder() {
        val a = node("n", name = "alpha", updatedAt = 10)
        val b = node("n", name = "beta", updatedAt = 10)

        val first = merger.merge(manifest(1, a), manifest(1, b)).nodes.single()
        val second = merger.merge(manifest(1, b), manifest(1, a)).nodes.single()

        assertEquals(first, second)
    }

    @Test
    fun deletedFolderCascadesToDescendants() {
        val folder = node("folder", name = "Docs", kind = VaultNode.KIND_FOLDER, updatedAt = 100, deletedAt = 100)
        val child = node("child", parentId = "folder", updatedAt = 50)
        val grandchild = node("grandchild", parentId = "child", updatedAt = 40)

        val merged = merger.merge(manifest(1, folder, child, grandchild), manifest(1))

        assertEquals(3, merged.nodes.size)
        merged.nodes.forEach { n ->
            assertNotNull("${n.id} should be a tombstone", n.deletedAt)
            assertEquals(100L, n.deletedAt)
        }
    }

    @Test
    fun liveChildOfMissingFolderIsTombstoned() {
        val orphan = node("orphan", parentId = "missing", updatedAt = 33)

        val merged = merger.merge(manifest(1, orphan), manifest(1))

        assertNotNull(merged.nodes.single().deletedAt)
        assertEquals(33L, merged.nodes.single().deletedAt)
    }

    private fun manifest(updatedAt: Long, vararg nodes: VaultNode) =
        VaultManifest(updatedAt = updatedAt, nodes = nodes.toList())

    private fun node(
        id: String,
        name: String = id,
        kind: String = VaultNode.KIND_FILE,
        parentId: String? = null,
        updatedAt: Long,
        deletedAt: Long? = null,
    ) = VaultNode(
        id = id,
        parentId = parentId,
        name = name,
        kind = kind,
        size = if (kind == VaultNode.KIND_FILE) 10 else 0,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
    )
}
