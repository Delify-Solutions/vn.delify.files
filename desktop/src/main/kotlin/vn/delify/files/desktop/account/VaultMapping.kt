package vn.delify.files.desktop.account

import vn.delify.files.sync.VaultCrypto
import vn.delify.files.sync.VaultManifest
import vn.delify.files.sync.VaultNode
import java.io.File
import java.net.URLConnection
import java.nio.file.Files
import java.util.UUID

/** A plaintext file that must be encrypted and uploaded before the manifest can be pushed. */
data class PendingUpload(
    val nodeId: String,
    val file: File,
    val size: Long,
    val mtime: Long,
)

/** Filesystem scan result for one sync pass. */
data class VaultScan(
    val manifest: VaultManifest,
    val uploads: List<PendingUpload>,
    val refs: Map<String, LocalObjectRef>,
    val remoteOnly: Set<String>,
)

/**
 * Maps a local vault folder to the encrypted [VaultManifest].
 *
 * Node ids are stable across scans: a path that existed in the previous manifest keeps its
 * id. A vanished path becomes a tombstone. Manifest entries stored by other devices for
 * S3/WebDAV/Telegram sources are preserved instead of being mistaken for local deletions.
 */
object VaultMapping {
    const val STORAGE_SYNC = "sync"

    fun scan(
        root: File,
        previous: VaultManifest?,
        refs: Map<String, LocalObjectRef>,
        preserveMissing: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): VaultScan {
        val previousNodes = previous?.nodes.orEmpty()
        val previousById = previousNodes.associateBy { it.id }
        val previousByPath = HashMap<String, VaultNode>()
        previousNodes.forEach { node ->
            if (node.deletedAt != null || node.storage != STORAGE_SYNC) return@forEach
            relativePath(node, previousById)?.let { previousByPath[it] = node }
        }

        val nodes = LinkedHashMap<String, VaultNode>()
        val refsOut = HashMap<String, LocalObjectRef>()
        val uploads = ArrayList<PendingUpload>()
        val remoteOnly = LinkedHashSet<String>()

        fun walk(directory: File, parentId: String?, prefix: String) {
            val entries = directory.listFiles()?.sortedWith(
                compareBy(String.CASE_INSENSITIVE_ORDER) { it.name },
            ) ?: return
            for (entry in entries) {
                if (Files.isSymbolicLink(entry.toPath())) continue
                val relative = if (prefix.isEmpty()) entry.name else "$prefix/${entry.name}"
                val previousNode = previousByPath[relative]
                val nodeId = previousNode?.id ?: UUID.randomUUID().toString()
                when {
                    entry.isDirectory -> {
                        val node = if (
                            previousNode != null &&
                            previousNode.kind == VaultNode.KIND_FOLDER &&
                            previousNode.parentId == parentId &&
                            previousNode.name == entry.name
                        ) {
                            previousNode
                        } else {
                            val created = previousNode?.createdAt?.takeIf { it > 0 }
                                ?: entry.lastModified().takeIf { it > 0 }
                                ?: now
                            VaultNode(
                                id = nodeId,
                                parentId = parentId,
                                name = entry.name,
                                kind = VaultNode.KIND_FOLDER,
                                storage = STORAGE_SYNC,
                                encrypted = false,
                                createdAt = created,
                                updatedAt = now,
                            )
                        }
                        nodes[nodeId] = node
                        walk(entry, nodeId, relative)
                    }
                    entry.isFile -> {
                        val size = entry.length()
                        val mtime = entry.lastModified()
                        val ref = refs[nodeId]
                        val unchanged = previousNode != null &&
                            previousNode.kind == VaultNode.KIND_FILE &&
                            previousNode.parentId == parentId &&
                            previousNode.name == entry.name &&
                            previousNode.objectId != null &&
                            previousNode.size == size &&
                            ref != null &&
                            ref.objectId == previousNode.objectId &&
                            ref.size == size &&
                            ref.mtime == mtime
                        if (unchanged) {
                            nodes[nodeId] = previousNode!!
                            refsOut[nodeId] = ref!!
                        } else {
                            val created = previousNode?.createdAt?.takeIf { it > 0 }
                                ?: mtime.takeIf { it > 0 }
                                ?: now
                            nodes[nodeId] = VaultNode(
                                id = nodeId,
                                parentId = parentId,
                                name = entry.name,
                                kind = VaultNode.KIND_FILE,
                                size = size,
                                mime = mimeType(entry.name),
                                objectId = null,
                                storage = STORAGE_SYNC,
                                encrypted = true,
                                createdAt = created,
                                updatedAt = now,
                            )
                            uploads += PendingUpload(nodeId, entry, size, mtime)
                        }
                    }
                }
            }
        }

        if (root.isDirectory) walk(root, null, "")

        // Keep metadata-only entries from other transports and their folder ancestors.
        for (node in previousNodes) {
            if (node.deletedAt != null || node.storage == STORAGE_SYNC) continue
            nodes[node.id] = node
            remoteOnly += node.id
            var parentId = node.parentId
            var guard = 0
            while (parentId != null && guard++ < 256) {
                val parent = previousById[parentId] ?: break
                if (parent.deletedAt != null) break
                if (parent.id !in nodes) nodes[parent.id] = parent
                remoteOnly += parent.id
                parentId = parent.parentId
            }
        }

        // Preserve old tombstones and tombstone paths that disappeared locally.
        for (node in previousNodes) {
            if (node.id in nodes) continue
            if (node.deletedAt != null) {
                nodes[node.id] = node
                continue
            }
            if (node.storage != STORAGE_SYNC) continue
            if (preserveMissing) {
                nodes[node.id] = node
                continue
            }
            val deletedAt = now.coerceAtLeast(node.updatedAt)
            nodes[node.id] = node.copy(
                deletedAt = deletedAt,
                updatedAt = maxOf(node.updatedAt, deletedAt),
            )
        }

        val sorted = nodes.values.sortedBy { it.id }
        val changed = !nodesEqual(sorted, previousNodes)
        return VaultScan(
            manifest = VaultManifest(
                version = maxOf(previous?.version ?: 0, VaultCrypto.MANIFEST_VERSION),
                updatedAt = if (changed) now else previous?.updatedAt ?: 0,
                nodes = sorted,
            ),
            uploads = uploads,
            refs = refsOut,
            remoteOnly = remoteOnly,
        )
    }

    /** Fills the object ids produced by uploads and marks the affected nodes changed. */
    fun applyObjectIds(scan: VaultScan, objectIds: Map<String, String>, now: Long): VaultManifest {
        if (objectIds.isEmpty()) return scan.manifest
        var changed = false
        val nodes = scan.manifest.nodes.map { node ->
            val objectId = objectIds[node.id]
            if (objectId == null || node.objectId == objectId) {
                node
            } else {
                changed = true
                node.copy(objectId = objectId, updatedAt = maxOf(node.updatedAt, now))
            }
        }
        return scan.manifest.copy(
            updatedAt = if (changed) maxOf(scan.manifest.updatedAt, now) else scan.manifest.updatedAt,
            nodes = nodes,
        )
    }

    /** Relative path for a node, or null when an ancestor is missing or cyclic. */
    fun relativePath(node: VaultNode, byId: Map<String, VaultNode>): String? {
        val parts = ArrayDeque<String>()
        val seen = HashSet<String>()
        var current: VaultNode? = node
        while (current != null) {
            if (!seen.add(current.id)) return null
            parts.addFirst(safeSegment(current.name))
            val parentId = current.parentId ?: return parts.joinToString("/")
            current = byId[parentId] ?: return null
        }
        return null
    }

    /** Relative paths for every node that can be resolved, including tombstones. */
    fun relativePaths(manifest: VaultManifest): Map<String, String> {
        val byId = manifest.nodes.associateBy { it.id }
        val result = LinkedHashMap<String, String>(manifest.nodes.size)
        manifest.nodes.forEach { node ->
            relativePath(node, byId)?.let { result[node.id] = it }
        }
        return result
    }

    /** Resolves [relative] under [root], refusing traversal outside the vault folder. */
    fun resolve(root: File, relative: String): File? {
        val rootPath = root.absoluteFile.toPath().normalize()
        val target = rootPath.resolve(relative).normalize()
        if (!target.startsWith(rootPath)) return null
        if (target == rootPath) return null
        return target.toFile()
    }

    fun safeSegment(name: String): String {
        val cleaned = name
            .replace('/', '_')
            .replace('\\', '_')
            .replace('\u0000', '_')
            .trim()
        return when (cleaned) {
            "", ".", ".." -> "_"
            else -> cleaned
        }
    }

    fun mimeType(name: String): String =
        URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream"

    fun manifestsEqual(a: VaultManifest, b: VaultManifest): Boolean = nodesEqual(a.nodes, b.nodes)

    fun nodesEqual(a: List<VaultNode>, b: List<VaultNode>): Boolean {
        if (a.size != b.size) return false
        val right = b.associateBy { it.id }
        return a.all { left -> right[left.id]?.let { sameContent(left, it) } == true }
    }

    fun sameContent(a: VaultNode, b: VaultNode): Boolean =
        a.id == b.id &&
            a.parentId == b.parentId &&
            a.name == b.name &&
            a.kind == b.kind &&
            a.size == b.size &&
            a.mime == b.mime &&
            a.objectId == b.objectId &&
            a.storage == b.storage &&
            a.encrypted == b.encrypted &&
            a.createdAt == b.createdAt &&
            a.deletedAt == b.deletedAt
}
