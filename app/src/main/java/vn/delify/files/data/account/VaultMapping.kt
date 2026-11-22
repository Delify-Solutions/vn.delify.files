package vn.delify.files.data.account

import vn.delify.files.data.LibraryFolder
import vn.delify.files.data.LibraryItem
import vn.delify.files.data.LibrarySource
import vn.delify.files.data.LibraryStore
import vn.delify.files.sync.VaultCrypto
import vn.delify.files.sync.VaultManifest
import vn.delify.files.sync.VaultNode

/** Size/mtime of the plaintext file that produced a content-addressed object. */
data class LocalObjectRef(
    val objectId: String,
    val size: Long,
    val mtime: Long,
)

/** Mapping between the app's local library and the encrypted vault manifest. */
object VaultMapping {
    const val STORAGE_DEVICE = "sync"
    const val STORAGE_S3 = "s3"
    const val STORAGE_WEBDAV = "webdav"
    const val STORAGE_TELEGRAM = "telegram"

    fun storageFor(source: LibrarySource): String = when (source) {
        LibrarySource.DEVICE -> STORAGE_DEVICE
        LibrarySource.S3 -> STORAGE_S3
        LibrarySource.WEBDAV -> STORAGE_WEBDAV
        LibrarySource.TELEGRAM -> STORAGE_TELEGRAM
    }

    fun sourceFor(storage: String): LibrarySource? = when (storage) {
        STORAGE_DEVICE -> LibrarySource.DEVICE
        STORAGE_S3 -> LibrarySource.S3
        STORAGE_WEBDAV -> LibrarySource.WEBDAV
        STORAGE_TELEGRAM -> LibrarySource.TELEGRAM
        else -> null
    }

    /**
     * Builds the local manifest that is merged with the server's manifest.
     *
     * [previous] supplies timestamps and tombstones. A node that disappeared from the
     * library becomes a tombstone so other devices delete it too. [remoteOnly] contains
     * ids of metadata-only remote nodes that are not materialised on this device;
     * they are preserved instead of being treated as deleted. [preserveIds] are local
     * items whose plaintext file is missing but whose previously uploaded object should
     * stay referenced. [objectIds] maps local device items to their uploaded objects.
     */
    fun buildLocalManifest(
        folders: List<LibraryFolder>,
        items: List<LibraryItem>,
        previous: VaultManifest,
        objectIds: Map<String, String>,
        remoteOnly: Set<String> = emptySet(),
        preserveIds: Set<String> = emptySet(),
        now: Long = System.currentTimeMillis(),
    ): VaultManifest {
        val previousById = previous.nodes.associateBy { it.id }
        val result = LinkedHashMap<String, VaultNode>()
        val liveIds = HashSet<String>()

        for (folder in folders) {
            liveIds += folder.id
            val desired = VaultNode(
                id = folder.id,
                parentId = if (folder.id == LibraryStore.ROOT_ID) {
                    null
                } else {
                    folder.parentId.ifBlank { LibraryStore.ROOT_ID }
                },
                name = folder.name,
                kind = VaultNode.KIND_FOLDER,
                storage = STORAGE_DEVICE,
                encrypted = false,
                createdAt = folder.createdAt,
                updatedAt = 0,
            )
            result[folder.id] = withTimestamp(desired, previousById[folder.id], now)
        }

        for (item in items) {
            val previousNode = previousById[item.id]
            if (item.id in preserveIds) {
                if (previousNode != null) result[item.id] = previousNode.copy(updatedAt = previousNode.updatedAt)
                continue
            }
            val objectId = objectIds[item.id]
            val isDevice = item.source == LibrarySource.DEVICE
            if (isDevice && objectId == null) {
                // The plaintext file is not available and was never uploaded.
                if (previousNode != null) result[item.id] = previousNode
                continue
            }
            liveIds += item.id
            val desired = VaultNode(
                id = item.id,
                parentId = item.folderId.ifBlank { LibraryStore.ROOT_ID },
                name = item.name,
                kind = VaultNode.KIND_FILE,
                size = item.size,
                mime = item.mime,
                objectId = objectId,
                storage = storageFor(item.source),
                encrypted = isDevice || item.encrypted,
                createdAt = item.addedAt,
                updatedAt = 0,
            )
            result[item.id] = withTimestamp(desired, previousNode, now)
        }

        // Metadata-only items that this device never materialised stay in the manifest.
        for (id in remoteOnly) {
            if (id in liveIds || id in preserveIds) continue
            val previousNode = previousById[id] ?: continue
            if (previousNode.deletedAt == null) {
                result[id] = previousNode
                liveIds += id
            }
        }

        // Keep existing tombstones and turn vanished nodes into new ones.
        for (previousNode in previous.nodes) {
            if (previousNode.id in result) continue
            if (previousNode.deletedAt != null) {
                result[previousNode.id] = previousNode
            } else {
                val deletedAt = now.coerceAtLeast(previousNode.updatedAt)
                result[previousNode.id] = previousNode.copy(
                    deletedAt = deletedAt,
                    updatedAt = deletedAt,
                )
            }
        }

        val nodes = result.values.sortedBy { it.id }
        val changed = !nodesEqual(nodes, previous.nodes)
        return VaultManifest(
            version = maxOf(previous.version, VaultCrypto.MANIFEST_VERSION),
            updatedAt = if (changed) now else previous.updatedAt,
            nodes = nodes,
        )
    }

    /** Content equality ignoring [VaultNode.updatedAt] and manifest timestamps. */
    fun manifestsEqual(a: VaultManifest, b: VaultManifest): Boolean =
        nodesEqual(a.nodes, b.nodes)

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

    private fun withTimestamp(desired: VaultNode, previous: VaultNode?, now: Long): VaultNode {
        if (previous != null && sameContent(previous, desired)) {
            return previous.copy(updatedAt = previous.updatedAt)
        }
        return desired.copy(
            createdAt = previous?.createdAt?.takeIf { it > 0 } ?: desired.createdAt,
            updatedAt = now,
        )
    }
}
