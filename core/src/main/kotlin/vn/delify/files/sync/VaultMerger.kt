package vn.delify.files.sync

/**
 * Deterministic merge of vault manifests.
 *
 * Merge rules:
 * - Union nodes by [VaultNode.id]; when both sides contain an id, the node with the
 *   newest [VaultNode.updatedAt] wins.
 * - At equal timestamps a tombstone wins over a live node, and the newest
 *   [VaultNode.deletedAt] wins between two tombstones.
 * - A live node whose ancestor folder is tombstoned (or missing from the merged tree)
 *   is itself converted to a tombstone, so a deleted folder never exposes live children.
 * - Output is sorted by id, making the encrypted manifest byte-for-byte reproducible for
 *   the same inputs.
 */
class VaultMerger {

    /** Merges two manifests without mutating either argument. */
    fun merge(local: VaultManifest, remote: VaultManifest): VaultManifest {
        val merged = LinkedHashMap<String, VaultNode>(local.nodes.size + remote.nodes.size)
        local.nodes.forEach { node ->
            merged[node.id] = merged[node.id]?.let { pickWinner(it, node) } ?: node
        }
        remote.nodes.forEach { node ->
            merged[node.id] = merged[node.id]?.let { pickWinner(it, node) } ?: node
        }
        enforceFolderConsistency(merged)
        return VaultManifest(
            version = maxOf(local.version, remote.version, VaultCrypto.MANIFEST_VERSION),
            updatedAt = maxOf(local.updatedAt, remote.updatedAt),
            nodes = merged.values.sortedBy { it.id },
        )
    }

    private fun pickWinner(a: VaultNode, b: VaultNode): VaultNode {
        if (a.updatedAt != b.updatedAt) return if (a.updatedAt > b.updatedAt) a else b

        val aDeleted = a.deletedAt != null
        val bDeleted = b.deletedAt != null
        if (aDeleted != bDeleted) return if (aDeleted) a else b
        if (aDeleted && a.deletedAt != b.deletedAt) {
            return if ((a.deletedAt ?: Long.MIN_VALUE) > (b.deletedAt ?: Long.MIN_VALUE)) a else b
        }

        // Same logical timestamp: choose a stable side so merge(local, remote) is
        // independent of argument order.
        return if (tieBreakKey(a) >= tieBreakKey(b)) a else b
    }

    private fun tieBreakKey(node: VaultNode): String = buildString {
        append(node.parentId).append('\u0000')
        append(node.name).append('\u0000')
        append(node.kind).append('\u0000')
        append(node.size).append('\u0000')
        append(node.mime).append('\u0000')
        append(node.objectId).append('\u0000')
        append(node.storage).append('\u0000')
        append(node.encrypted).append('\u0000')
        append(node.createdAt).append('\u0000')
        append(node.updatedAt).append('\u0000')
        append(node.deletedAt)
    }

    /**
     * Propagates folder tombstones down the tree. Each pass tombstones one more level,
     * and every rewrite only turns a live node into a tombstone, so this terminates.
     */
    private fun enforceFolderConsistency(nodes: MutableMap<String, VaultNode>) {
        var changed = true
        while (changed) {
            changed = false
            for (node in nodes.values.toList()) {
                if (node.deletedAt != null) continue
                val parentId = node.parentId ?: continue
                val parent = nodes[parentId]
                val deletedAt = when {
                    parent == null -> node.updatedAt
                    parent.deletedAt != null -> maxOf(node.updatedAt, parent.deletedAt)
                    else -> continue
                }
                nodes[node.id] = node.copy(
                    deletedAt = deletedAt,
                    updatedAt = maxOf(node.updatedAt, deletedAt),
                )
                changed = true
            }
        }
    }

    companion object {
        /** Convenience for callers that do not need to retain a merger instance. */
        fun merge(local: VaultManifest, remote: VaultManifest): VaultManifest =
            VaultMerger().merge(local, remote)
    }
}
