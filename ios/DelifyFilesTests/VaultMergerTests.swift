import XCTest
@testable import DelifyFiles

final class VaultMergerTests: XCTestCase {
    private let merger = VaultMerger()

    func testUnionsNodesAndSortsById() {
        let local = manifest(10, node("b", updatedAt: 1), node("a", updatedAt: 1))
        let remote = manifest(20, node("c", updatedAt: 1))

        let merged = merger.merge(local: local, remote: remote)

        XCTAssertEqual(merged.nodes.map(\.id), ["a", "b", "c"])
        XCTAssertEqual(merged.updatedAt, 20)
        XCTAssertEqual(merged.version, 1)
    }

    func testNewestUpdatedAtWinsRegardlessOfArgumentOrder() {
        let local = manifest(1, node("n", name: "new", updatedAt: 20))
        let remote = manifest(1, node("n", name: "old", updatedAt: 10))

        XCTAssertEqual(merger.merge(local: local, remote: remote).nodes[0].name, "new")
        XCTAssertEqual(merger.merge(local: remote, remote: local).nodes[0].name, "new")
    }

    func testTombstoneWinsOverOlderLiveChange() {
        let live = node("n", updatedAt: 5)
        let tombstone = node("n", updatedAt: 10, deletedAt: 10)

        let merged = merger.merge(local: manifest(1, live), remote: manifest(1, tombstone))
        XCTAssertEqual(merged.nodes[0].deletedAt, 10)

        let reversed = merger.merge(local: manifest(1, tombstone), remote: manifest(1, live))
        XCTAssertEqual(reversed.nodes[0].deletedAt, 10)
    }

    func testNewerLiveChangeBeatsOlderTombstone() {
        let tombstone = node("n", updatedAt: 5, deletedAt: 5)
        let live = node("n", updatedAt: 50)

        let merged = merger.merge(local: manifest(1, tombstone), remote: manifest(1, live))
        XCTAssertNil(merged.nodes[0].deletedAt)
        XCTAssertEqual(merged.nodes[0].updatedAt, 50)
    }

    func testTombstoneWinsTimestampTie() {
        let live = node("n", updatedAt: 10)
        let tombstone = node("n", updatedAt: 10, deletedAt: 10)

        XCTAssertNotNil(merger.merge(local: manifest(1, live), remote: manifest(1, tombstone)).nodes[0].deletedAt)
        XCTAssertNotNil(merger.merge(local: manifest(1, tombstone), remote: manifest(1, live)).nodes[0].deletedAt)
    }

    func testEqualTimestampsAreDeterministicAcrossArgumentOrder() {
        let a = node("n", name: "alpha", updatedAt: 10)
        let b = node("n", name: "beta", updatedAt: 10)

        let first = merger.merge(local: manifest(1, a), remote: manifest(1, b)).nodes[0]
        let second = merger.merge(local: manifest(1, b), remote: manifest(1, a)).nodes[0]
        XCTAssertEqual(first, second)
    }

    func testDeletedFolderCascadesToDescendants() {
        let folder = node(
            "folder",
            name: "Docs",
            kind: VaultNode.kindFolder,
            updatedAt: 100,
            deletedAt: 100
        )
        let child = node("child", parentId: "folder", updatedAt: 50)
        let grandchild = node("grandchild", parentId: "child", updatedAt: 40)

        let merged = merger.merge(
            local: manifest(1, folder, child, grandchild),
            remote: manifest(1)
        )

        XCTAssertEqual(merged.nodes.count, 3)
        for item in merged.nodes {
            XCTAssertEqual(item.deletedAt, 100, "\(item.id) should be a tombstone")
        }
    }

    func testLiveChildOfMissingFolderIsTombstoned() {
        let orphan = node("orphan", parentId: "missing", updatedAt: 33)

        let merged = merger.merge(local: manifest(1, orphan), remote: manifest(1))

        XCTAssertEqual(merged.nodes[0].deletedAt, 33)
        XCTAssertEqual(merged.nodes[0].updatedAt, 33)
    }

    func testMergeDoesNotMutateInputs() {
        let local = manifest(1, node("a", updatedAt: 1))
        let remote = manifest(2, node("b", updatedAt: 2))
        let localBefore = local
        let remoteBefore = remote

        _ = merger.merge(local: local, remote: remote)

        XCTAssertEqual(local, localBefore)
        XCTAssertEqual(remote, remoteBefore)
    }

    // MARK: - Helpers

    private func manifest(_ updatedAt: Int64, _ nodes: VaultNode...) -> VaultManifest {
        VaultManifest(updatedAt: updatedAt, nodes: nodes)
    }

    private func node(
        _ id: String,
        name: String? = nil,
        kind: String = VaultNode.kindFile,
        parentId: String? = nil,
        updatedAt: Int64,
        deletedAt: Int64? = nil
    ) -> VaultNode {
        VaultNode(
            id: id,
            parentId: parentId,
            name: name ?? id,
            kind: kind,
            size: kind == VaultNode.kindFile ? 10 : 0,
            createdAt: 0,
            updatedAt: updatedAt,
            deletedAt: deletedAt
        )
    }
}
