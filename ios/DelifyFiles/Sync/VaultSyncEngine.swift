import Foundation

struct SyncProgressUpdate: Sendable, Equatable {
    var message: String
    var completed: Int
    var total: Int

    var fraction: Double? {
        guard total > 0 else { return nil }
        return min(1, max(0, Double(completed) / Double(total)))
    }
}

struct VaultSyncResult: Sendable {
    var revision: Int64
    var manifest: VaultManifest
    var uploadedObjects: Int
    var downloadedFiles: Int
    var changed: Bool
    var remoteUpdate: Bool
}

enum VaultSyncError: Error, LocalizedError, Sendable, Equatable {
    case invalidSalt
    case unsafePath(String)
    case missingObject(String)
    case fileReadFailed(String)

    var errorDescription: String? {
        switch self {
        case .invalidSalt:
            return "Máy chủ trả về vault salt không hợp lệ"
        case .unsafePath(let path):
            return "Đường dẫn không an toàn: \(path)"
        case .missingObject(let id):
            return "Thiếu object \(id) trên máy chủ"
        case .fileReadFailed(let name):
            return "Không đọc được \(name)"
        }
    }
}

/// Plaintext local bookkeeping for the sync engine. Stored in Application Support,
/// never sent to the server. The passphrase is not stored here.
struct LocalSyncIndex: Codable, Sendable {
    var manifest: VaultManifest
    var paths: [String: String]
    var fingerprints: [String: FileFingerprint]

    static let empty = LocalSyncIndex(
        manifest: VaultManifest(),
        paths: [:],
        fingerprints: [:]
    )
}

struct FileFingerprint: Codable, Sendable, Equatable {
    var size: Int64
    var modified: Int64
    var objectId: String
}

private struct ScanEntry: Sendable {
    let relativePath: String
    let url: URL
    let isDirectory: Bool
    let size: Int64
    let modified: Int64
}

private struct PendingObject: Sendable {
    let id: String
    let fileURL: URL
}

private struct LocalBuild: Sendable {
    var manifest: VaultManifest
    var pending: [PendingObject]
    var changed: Bool
    var nodesByPath: [String: VaultNode]
    var objectIdsByPath: [String: String]
}

/// One complete vault sync: state → pull/decrypt → scan/encrypt → merge → apply
/// remote changes → upload objects → push manifest with conflict retries.
///
/// The engine only ever gives ciphertext to `SyncApiClient`. The passphrase is passed
/// in for the duration of the call and is not retained.
struct VaultSyncEngine: Sendable {
    static let maxConflictRetries = 3

    let api: SyncApiClient
    let documents: URL
    let stateDirectory: URL

    init(
        api: SyncApiClient,
        documents: URL = LocalPaths.documents,
        stateDirectory: URL = LocalPaths.applicationSupport
            .appendingPathComponent("DelifySync", isDirectory: true)
    ) {
        self.api = api
        self.documents = documents
        self.stateDirectory = stateDirectory
    }

    var indexURL: URL { stateDirectory.appendingPathComponent("index.json") }

    func sync(
        passphrase: String,
        progress: @Sendable (SyncProgressUpdate) -> Void
    ) async throws -> VaultSyncResult {
        let fm = FileManager.default
        let tempRoot = stateDirectory
            .appendingPathComponent("tmp", isDirectory: true)
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try fm.createDirectory(at: tempRoot, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: tempRoot) }

        progress(SyncProgressUpdate(message: "Đang lấy trạng thái vault…", completed: 0, total: 1))
        let state = try await api.state()
        let hasRemoteManifest = state.revision > 0
        let salt: Data
        let encodedSalt: String
        if let rawSalt = state.vaultSalt?.trimmingCharacters(in: .whitespacesAndNewlines),
           !rawSalt.isEmpty {
            guard let decoded = Self.decodeSalt(rawSalt), !decoded.isEmpty else {
                throw VaultSyncError.invalidSalt
            }
            salt = decoded
            encodedSalt = rawSalt
        } else {
            guard !hasRemoteManifest else { throw VaultSyncError.invalidSalt }
            salt = VaultCrypto.generateSalt()
            encodedSalt = salt.base64EncodedString()
        }

        progress(SyncProgressUpdate(message: "Đang tạo khoá từ cụm mật khẩu…", completed: 0, total: 1))
        let key = try VaultCrypto.deriveKey(passphrase: passphrase, salt: salt)

        progress(SyncProgressUpdate(message: "Đang tải manifest…", completed: 0, total: 1))
        let remoteBytes = try await api.getManifest()
        var remoteManifest: VaultManifest?
        if !remoteBytes.isEmpty {
            remoteManifest = try VaultCrypto.decryptManifest(remoteBytes, key: key)
        }
        var expectedRevision = await api.lastManifestRevision

        let index = loadIndex()
        let now = Self.nowMillis()
        let build = try buildLocal(
            index: index,
            remote: remoteManifest,
            passphrase: passphrase,
            now: now,
            tempRoot: tempRoot,
            progress: progress
        )

        let merger = VaultMerger()
        var merged = remoteManifest.map {
            merger.merge(local: build.manifest, remote: $0)
        } ?? build.manifest

        progress(SyncProgressUpdate(message: "Đang áp dụng thay đổi từ máy chủ…", completed: 0, total: 1))
        let applied = try await apply(
            merged: merged,
            localNodesByPath: build.nodesByPath,
            localObjectIdsByPath: build.objectIdsByPath,
            passphrase: passphrase,
            tempRoot: tempRoot,
            progress: progress
        )
        var downloadedFiles = applied.downloaded

        let remoteNodes = remoteManifest?.nodes ?? []
        var needsPush = remoteManifest == nil || !Self.sameNodes(merged.nodes, remoteNodes)
        if needsPush {
            merged.updatedAt = max(merged.updatedAt, now)
        }

        // Objects are immutable and content-addressed; only upload blobs that survived
        // the merge (a remote tombstone or a newer remote file can win).
        let survivingObjectIds = Set(merged.nodes.compactMap { $0.deletedAt == nil ? $0.objectId : nil })
        let pending = build.pending.filter { survivingObjectIds.contains($0.id) }
        var uploaded = 0
        if !pending.isEmpty {
            for (offset, object) in pending.enumerated() {
                progress(SyncProgressUpdate(
                    message: "Đang tải object \(offset + 1)/\(pending.count)…",
                    completed: offset,
                    total: pending.count
                ))
                do {
                    _ = try await api.putObject(fileAt: object.fileURL, id: object.id)
                    uploaded += 1
                } catch let error as SyncHttpError where error.isConflict {
                    // Already stored with identical ciphertext.
                }
            }
        }

        var revision = max(expectedRevision, state.revision)
        var retries = 0
        while true {
            if !needsPush {
                revision = max(expectedRevision, state.revision)
                break
            }

            progress(SyncProgressUpdate(message: "Đang đẩy manifest…", completed: 0, total: 1))
            merged.updatedAt = max(merged.updatedAt, Self.nowMillis())
            let ciphertext = try VaultCrypto.encryptManifest(merged, key: key)
            do {
                revision = try await api.putManifest(
                    bytes: ciphertext,
                    expectedRevision: expectedRevision,
                    vaultSalt: encodedSalt
                )
                break
            } catch let error as SyncHttpError where error.isConflict {
                guard retries < Self.maxConflictRetries else { throw error }
                retries += 1

                let conflictRevision: Int64
                if let revision = error.revision {
                    conflictRevision = revision
                } else {
                    conflictRevision = try await api.state().revision
                }
                progress(SyncProgressUpdate(
                    message: "Xung đột revision, đồng bộ lại (\(retries)/\(Self.maxConflictRetries))…",
                    completed: 0,
                    total: 1
                ))
                let newerBytes = try await api.getManifest()
                if !newerBytes.isEmpty {
                    let newer = try VaultCrypto.decryptManifest(newerBytes, key: key)
                    merged = merger.merge(local: merged, remote: newer)
                    let reapplied = try await apply(
                        merged: merged,
                        localNodesByPath: build.nodesByPath,
                        localObjectIdsByPath: build.objectIdsByPath,
                        passphrase: passphrase,
                        tempRoot: tempRoot,
                        progress: progress
                    )
                    downloadedFiles = max(downloadedFiles, reapplied.downloaded)
                }
                expectedRevision = await api.lastManifestRevision
                if expectedRevision == 0 { expectedRevision = conflictRevision }
                needsPush = true
            }
        }

        saveIndex(Self.makeIndex(manifest: merged, documents: documents))
        progress(SyncProgressUpdate(message: "Đồng bộ hoàn tất", completed: 1, total: 1))
        return VaultSyncResult(
            revision: revision,
            manifest: merged,
            uploadedObjects: uploaded,
            downloadedFiles: downloadedFiles,
            changed: build.changed || uploaded > 0,
            remoteUpdate: downloadedFiles > 0 || (remoteManifest != nil && expectedRevision > state.revision)
        )
    }

    // MARK: - Local scanning and encryption

    private func buildLocal(
        index: LocalSyncIndex,
        remote: VaultManifest?,
        passphrase: String,
        now: Int64,
        tempRoot: URL,
        progress: @Sendable (SyncProgressUpdate) -> Void
    ) throws -> LocalBuild {
        progress(SyncProgressUpdate(message: "Đang quét thư mục Documents…", completed: 0, total: 1))
        let entries = try scanTree()

        // Reuse ids from the previous local index and from the remote manifest so a
        // remote file keeps its identity when it appears locally.
        var baselineById: [String: VaultNode] = [:]
        for node in index.manifest.nodes {
            baselineById[node.id] = node
        }
        if let remote {
            for node in remote.nodes {
                if let current = baselineById[node.id] {
                    baselineById[node.id] = current.updatedAt >= node.updatedAt ? current : node
                } else {
                    baselineById[node.id] = node
                }
            }
        }
        var baselineByPath: [String: VaultNode] = [:]
        for node in baselineById.values {
            guard let path = Self.pathForNode(node, nodesById: baselineById) else { continue }
            if let current = baselineByPath[path] {
                baselineByPath[path] = current.updatedAt >= node.updatedAt ? current : node
            } else {
                baselineByPath[path] = node
            }
        }

        var nodesById: [String: VaultNode] = [:]
        for node in index.manifest.nodes where node.isTombstone {
            nodesById[node.id] = node
        }

        var pathToId: [String: String] = [:]
        var nodesByPath: [String: VaultNode] = [:]
        var objectIdsByPath: [String: String] = [:]
        var pending: [PendingObject] = []
        var reusedIds = Set<String>()

        let folders = entries.filter(\.isDirectory).sorted {
            $0.relativePath.split(separator: "/").count < $1.relativePath.split(separator: "/").count
        }
        let files = entries.filter { !$0.isDirectory }

        for folder in folders {
            let parentPath = Self.parentPath(folder.relativePath)
            let parentId = parentPath.flatMap { pathToId[$0] }
            let prior = baselineByPath[folder.relativePath]
            let id = prior?.id ?? UUID().uuidString
            reusedIds.insert(id)
            let createdAt = prior?.createdAt ?? (folder.modified > 0 ? folder.modified : now)
            let node = VaultNode(
                id: id,
                parentId: parentId,
                name: folder.url.lastPathComponent,
                kind: VaultNode.kindFolder,
                size: 0,
                mime: nil,
                objectId: nil,
                storage: "sync",
                encrypted: true,
                createdAt: createdAt,
                updatedAt: prior?.updatedAt ?? createdAt
            )
            nodesById[id] = node
            nodesByPath[folder.relativePath] = node
            pathToId[folder.relativePath] = id
        }

        if !files.isEmpty {
            var encryptedCount = 0
            for (offset, file) in files.enumerated() {
                let parentPath = Self.parentPath(file.relativePath)
                let parentId = parentPath.flatMap { pathToId[$0] }
                let prior = baselineByPath[file.relativePath]
                let fingerprint = index.fingerprints[file.relativePath]
                let id = prior?.id ?? UUID().uuidString
                reusedIds.insert(id)

                let canReuse = prior?.objectId != nil
                    && fingerprint?.objectId == prior?.objectId
                    && fingerprint?.size == file.size
                    && fingerprint?.modified == file.modified
                let objectId: String
                let updatedAt: Int64
                if canReuse, let reused = prior?.objectId, let prior {
                    objectId = reused
                    updatedAt = prior.updatedAt
                } else {
                    let destination = tempRoot
                        .appendingPathComponent("enc-\(UUID().uuidString).enc")
                    let result = try EncFile.encryptFile(
                        source: file.url,
                        passphrase: passphrase,
                        destination: destination
                    )
                    objectId = result.sha256Hex
                    let stampBase = file.modified > 0 ? file.modified : now
                    updatedAt = max(stampBase, (prior?.updatedAt ?? 0) + 1)
                    pending.append(PendingObject(id: result.sha256Hex, fileURL: result.url))
                    encryptedCount += 1
                }

                let createdAt = prior?.createdAt ?? (file.modified > 0 ? file.modified : now)
                let node = VaultNode(
                    id: id,
                    parentId: parentId,
                    name: file.url.lastPathComponent,
                    kind: VaultNode.kindFile,
                    size: file.size,
                    mime: FileKinds.mimeType(file.url.lastPathComponent),
                    objectId: objectId,
                    storage: "sync",
                    encrypted: true,
                    createdAt: createdAt,
                    updatedAt: updatedAt
                )
                nodesById[id] = node
                nodesByPath[file.relativePath] = node
                objectIdsByPath[file.relativePath] = objectId
                if encryptedCount > 0 {
                    progress(SyncProgressUpdate(
                        message: "Đang mã hoá \(offset + 1)/\(files.count) tệp…",
                        completed: offset + 1,
                        total: files.count
                    ))
                }
            }
        }

        // A previously known local node that is no longer represented is a tombstone.
        for node in index.manifest.nodes where !node.isTombstone && node.storage == "sync" {
            if reusedIds.contains(node.id) { continue }
            var tombstone = node
            tombstone.deletedAt = now
            tombstone.updatedAt = max(now, node.updatedAt + 1)
            nodesById[node.id] = tombstone
        }

        let localNodes = nodesById.values.sorted { $0.id < $1.id }
        let previousSyncNodes = index.manifest.nodes
            .filter { $0.storage == "sync" }
            .sorted { $0.id < $1.id }
        let changed = localNodes != previousSyncNodes

        return LocalBuild(
            manifest: VaultManifest(
                version: VaultCrypto.manifestVersion,
                updatedAt: changed ? now : index.manifest.updatedAt,
                nodes: localNodes
            ),
            pending: pending,
            changed: changed,
            nodesByPath: nodesByPath,
            objectIdsByPath: objectIdsByPath
        )
    }

    private func scanTree() throws -> [ScanEntry] {
        let fm = FileManager.default
        let keys: [URLResourceKey] = [
            .isDirectoryKey, .isSymbolicLinkKey, .fileSizeKey, .contentModificationDateKey,
        ]
        guard let enumerator = fm.enumerator(
            at: documents,
            includingPropertiesForKeys: keys,
            options: [.skipsHiddenFiles],
            errorHandler: { _, _ in true }
        ) else {
            throw VaultSyncError.fileReadFailed(documents.lastPathComponent)
        }

        var result: [ScanEntry] = []
        for case let url as URL in enumerator {
            let name = url.lastPathComponent
            if name == ".DS_Store" { continue }
            guard let values = try? url.resourceValues(forKeys: Set(keys)) else { continue }
            if values.isSymbolicLink == true { continue }
            guard let relative = Self.relativePath(of: url, under: documents) else { continue }
            let modified = Int64((values.contentModificationDate?.timeIntervalSince1970 ?? 0) * 1000)
            result.append(ScanEntry(
                relativePath: relative,
                url: url,
                isDirectory: values.isDirectory == true,
                size: Int64(values.fileSize ?? 0),
                modified: modified
            ))
        }
        return result
    }

    // MARK: - Applying remote changes

    private func apply(
        merged: VaultManifest,
        localNodesByPath: [String: VaultNode],
        localObjectIdsByPath: [String: String],
        passphrase: String,
        tempRoot: URL,
        progress: @Sendable (SyncProgressUpdate) -> Void
    ) async throws -> (downloaded: Int, removed: Int) {
        let fm = FileManager.default
        let nodesById = Dictionary(uniqueKeysWithValues: merged.nodes.map { ($0.id, $0) })

        var liveByPath: [String: VaultNode] = [:]
        for node in merged.nodes where !node.isTombstone && node.storage == "sync" {
            guard let path = Self.pathForNode(node, nodesById: nodesById) else { continue }
            if let current = liveByPath[path], current.updatedAt > node.updatedAt { continue }
            liveByPath[path] = node
        }

        var removed = 0
        for node in merged.nodes where node.isTombstone && node.storage == "sync" {
            guard let path = Self.pathForNode(node, nodesById: nodesById) else { continue }
            if liveByPath[path] != nil { continue }
            guard let url = try? Self.localURL(for: path, under: documents) else { continue }
            if fm.fileExists(atPath: url.path) {
                try? fm.removeItem(at: url)
                removed += 1
            }
        }

        let folders = liveByPath
            .filter { $0.value.isFolder }
            .sorted { $0.key.split(separator: "/").count < $1.key.split(separator: "/").count }
        for (path, _) in folders {
            if let url = try? Self.localURL(for: path, under: documents) {
                try? fm.createDirectory(at: url, withIntermediateDirectories: true)
            }
        }

        struct Download {
            let path: String
            let node: VaultNode
            let url: URL
        }
        var downloads: [Download] = []
        for (path, node) in liveByPath where !node.isFolder {
            guard let objectId = node.objectId, !objectId.isEmpty else { continue }
            guard let url = try? Self.localURL(for: path, under: documents) else {
                throw VaultSyncError.unsafePath(path)
            }
            if localObjectIdsByPath[path] == objectId { continue }
            if fm.fileExists(atPath: url.path),
               let localNode = localNodesByPath[path],
               localNode.updatedAt > node.updatedAt {
                continue
            }
            downloads.append(Download(path: path, node: node, url: url))
        }
        downloads.sort { $0.path < $1.path }

        for (offset, download) in downloads.enumerated() {
            guard let objectId = download.node.objectId else { continue }
            progress(SyncProgressUpdate(
                message: "Đang tải \(offset + 1)/\(downloads.count) tệp…",
                completed: offset,
                total: downloads.count
            ))
            let ciphertext: Data
            do {
                ciphertext = try await api.getObject(id: objectId)
            } catch let error as SyncHttpError where error.status == 404 {
                throw VaultSyncError.missingObject(objectId)
            }
            let encryptedTemp = tempRoot.appendingPathComponent("get-\(UUID().uuidString).enc")
            let plainTemp = tempRoot.appendingPathComponent("plain-\(UUID().uuidString)")
            try ciphertext.write(to: encryptedTemp, options: [.atomic])
            try EncFile.decryptFile(
                source: encryptedTemp,
                passphrase: passphrase,
                destination: plainTemp
            )
            let parent = download.url.deletingLastPathComponent()
            try fm.createDirectory(at: parent, withIntermediateDirectories: true)
            if fm.fileExists(atPath: download.url.path) {
                try? fm.removeItem(at: download.url)
            }
            try fm.moveItem(at: plainTemp, to: download.url)
            if download.node.updatedAt > 0 {
                try? fm.setAttributes(
                    [.modificationDate: Date(timeIntervalSince1970: Double(download.node.updatedAt) / 1000)],
                    ofItemAtPath: download.url.path
                )
            }
        }

        return (downloads.count, removed)
    }

    // MARK: - Index persistence

    private func loadIndex() -> LocalSyncIndex {
        guard let data = try? Data(contentsOf: indexURL),
              let index = try? JSONDecoder().decode(LocalSyncIndex.self, from: data) else {
            return .empty
        }
        return index
    }

    private func saveIndex(_ index: LocalSyncIndex) {
        do {
            try FileManager.default.createDirectory(
                at: stateDirectory,
                withIntermediateDirectories: true
            )
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys]
            let data = try encoder.encode(index)
            try data.write(to: indexURL, options: [.atomic])
            try? FileManager.default.setAttributes(
                [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                ofItemAtPath: indexURL.path
            )
        } catch {
            // Losing the index only costs a re-encryption on the next sync.
        }
    }

    static func makeIndex(manifest: VaultManifest, documents: URL) -> LocalSyncIndex {
        let nodesById = Dictionary(uniqueKeysWithValues: manifest.nodes.map { ($0.id, $0) })
        var paths: [String: String] = [:]
        var fingerprints: [String: FileFingerprint] = [:]
        for node in manifest.nodes where !node.isTombstone && node.storage == "sync" {
            guard let path = pathForNode(node, nodesById: nodesById) else { continue }
            paths[node.id] = path
            guard !node.isFolder, let objectId = node.objectId,
                  let url = try? localURL(for: path, under: documents),
                  let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
            else { continue }
            fingerprints[path] = FileFingerprint(
                size: Int64(values.fileSize ?? 0),
                modified: Int64((values.contentModificationDate?.timeIntervalSince1970 ?? 0) * 1000),
                objectId: objectId
            )
        }
        return LocalSyncIndex(manifest: manifest, paths: paths, fingerprints: fingerprints)
    }

    // MARK: - Paths and helpers

    static func pathForNode(_ node: VaultNode, nodesById: [String: VaultNode]) -> String? {
        var components: [String] = []
        var current: VaultNode? = node
        var visited = Set<String>()
        while let item = current {
            guard visited.insert(item.id).inserted else { return nil }
            guard let name = safeComponent(item.name) else { return nil }
            components.append(name)
            if let parentId = item.parentId {
                current = nodesById[parentId]
                if current == nil { return nil }
            } else {
                current = nil
            }
        }
        return components.reversed().joined(separator: "/")
    }

    static func localURL(for relativePath: String, under root: URL) throws -> URL {
        let components = relativePath.split(separator: "/", omittingEmptySubsequences: true)
        guard !components.isEmpty else { throw VaultSyncError.unsafePath(relativePath) }
        var url = root
        for component in components {
            guard let safe = safeComponent(String(component)) else {
                throw VaultSyncError.unsafePath(relativePath)
            }
            url.appendPathComponent(safe)
        }
        return url
    }

    private static func safeComponent(_ raw: String) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed != ".", trimmed != ".." else { return nil }
        let safe = KeyUtils.safeName(trimmed)
        guard !safe.isEmpty, safe != ".", safe != ".." else { return nil }
        return safe
    }

    private static func relativePath(of url: URL, under root: URL) -> String? {
        let rootPath = root.standardizedFileURL.path
        let filePath = url.standardizedFileURL.path
        guard filePath.hasPrefix(rootPath + "/") else { return nil }
        return String(filePath.dropFirst(rootPath.count + 1))
    }

    private static func parentPath(_ path: String) -> String? {
        guard let index = path.lastIndex(of: "/") else { return nil }
        return String(path[..<index])
    }

    private static func sameNodes(_ lhs: [VaultNode], _ rhs: [VaultNode]) -> Bool {
        lhs.sorted { $0.id < $1.id } == rhs.sorted { $0.id < $1.id }
    }

    private static func decodeSalt(_ value: String) -> Data? {
        if let data = Data(base64Encoded: value) { return data }
        var normalized = value
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        while normalized.count % 4 != 0 { normalized += "=" }
        return Data(base64Encoded: normalized)
    }

    private static func nowMillis() -> Int64 {
        Int64((Date().timeIntervalSince1970 * 1000).rounded())
    }
}
