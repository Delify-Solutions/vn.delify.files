import Foundation

/// Deterministic merge of vault manifests, ported from the Kotlin `VaultMerger`.
///
/// - Union nodes by `id`; newest `updatedAt` wins.
/// - At equal timestamps a tombstone wins over a live node, and the newest
///   `deletedAt` wins between two tombstones.
/// - A live node whose ancestor folder is tombstoned (or missing) becomes a tombstone.
/// - Nodes are sorted by id so the same inputs always produce the same manifest.
struct VaultMerger: Sendable {
    func merge(local: VaultManifest, remote: VaultManifest) -> VaultManifest {
        var merged: [String: VaultNode] = [:]
        merged.reserveCapacity(local.nodes.count + remote.nodes.count)
        for node in local.nodes {
            merged[node.id] = merged[node.id].map { pickWinner($0, node) } ?? node
        }
        for node in remote.nodes {
            merged[node.id] = merged[node.id].map { pickWinner($0, node) } ?? node
        }
        enforceFolderConsistency(&merged)
        return VaultManifest(
            version: max(local.version, remote.version, VaultCrypto.manifestVersion),
            updatedAt: max(local.updatedAt, remote.updatedAt),
            nodes: merged.values.sorted { $0.id < $1.id }
        )
    }

    private func pickWinner(_ a: VaultNode, _ b: VaultNode) -> VaultNode {
        if a.updatedAt != b.updatedAt {
            return a.updatedAt > b.updatedAt ? a : b
        }
        let aDeleted = a.deletedAt != nil
        let bDeleted = b.deletedAt != nil
        if aDeleted != bDeleted {
            return aDeleted ? a : b
        }
        if aDeleted, a.deletedAt != b.deletedAt {
            return (a.deletedAt ?? .min) > (b.deletedAt ?? .min) ? a : b
        }
        return tieBreakKey(a) >= tieBreakKey(b) ? a : b
    }

    private func tieBreakKey(_ node: VaultNode) -> String {
        [
            node.parentId ?? "",
            node.name,
            node.kind,
            String(node.size),
            node.mime ?? "",
            node.objectId ?? "",
            node.storage,
            String(node.encrypted),
            String(node.createdAt),
            String(node.updatedAt),
            node.deletedAt.map(String.init) ?? "",
        ].joined(separator: "\u{0}")
    }

    private func enforceFolderConsistency(_ nodes: inout [String: VaultNode]) {
        var changed = true
        while changed {
            changed = false
            for node in Array(nodes.values) where node.deletedAt == nil {
                guard let parentId = node.parentId else { continue }
                let parent = nodes[parentId]
                let deletedAt: Int64
                if let parent {
                    guard let parentDeletedAt = parent.deletedAt else { continue }
                    deletedAt = max(node.updatedAt, parentDeletedAt)
                } else {
                    deletedAt = node.updatedAt
                }
                var copy = node
                copy.deletedAt = deletedAt
                copy.updatedAt = max(node.updatedAt, deletedAt)
                nodes[node.id] = copy
                changed = true
            }
        }
    }

    static func merge(local: VaultManifest, remote: VaultManifest) -> VaultManifest {
        VaultMerger().merge(local: local, remote: remote)
    }
}
