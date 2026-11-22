import Foundation
import Observation

/// Persists S3/WebDAV connections as a plaintext JSON array in
/// `Application Support/connections.json`.
///
/// Secrets (`secretKey`, `sessionToken`, WebDAV password) are stored in the clear
/// by design, matching the Android app. The file is written with
/// `.completeUntilFirstUserAuthentication` protection. See ios/README.md.
@MainActor
@Observable
final class ConnectionStore {
    static let fileName = "connections.json"

    private(set) var connections: [Connection] = []
    private(set) var lastError: String?
    private let fileURL: URL

    init(fileURL: URL? = nil) {
        if let fileURL {
            self.fileURL = fileURL
        } else {
            self.fileURL = LocalPaths.applicationSupport.appendingPathComponent(Self.fileName)
        }
        load()
    }

    func connection(id: String) -> Connection? {
        connections.first { $0.id == id }
    }

    func save(_ connection: Connection) {
        var item = connection
        if item.id.trimmingCharacters(in: .whitespaces).isEmpty {
            item.id = UUID().uuidString
        }
        if let index = connections.firstIndex(where: { $0.id == item.id }) {
            connections[index] = item
        } else {
            connections.append(item)
        }
        persist()
    }

    func delete(id: String) {
        connections.removeAll { $0.id == id }
        persist()
    }

    func delete(at offsets: IndexSet) {
        connections.remove(atOffsets: offsets)
        persist()
    }

    func reload() {
        load()
    }

    private func load() {
        guard let data = try? Data(contentsOf: fileURL) else {
            connections = []
            return
        }
        do {
            connections = try JSONDecoder().decode([Connection].self, from: data)
            lastError = nil
        } catch {
            connections = []
            lastError = "Không đọc được connections.json: \(Formatters.humanError(error))"
        }
    }

    private func persist() {
        do {
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            let data = try encoder.encode(connections)
            try FileManager.default.createDirectory(
                at: fileURL.deletingLastPathComponent(),
                withIntermediateDirectories: true
            )
            try data.write(to: fileURL, options: [.atomic])
            try? FileManager.default.setAttributes(
                [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication],
                ofItemAtPath: fileURL.path
            )
            lastError = nil
        } catch {
            lastError = "Không lưu được kết nối: \(Formatters.humanError(error))"
        }
    }
}

/// Process-lifetime passphrase memory. Passphrases are never written to disk;
/// derived AES keys are additionally cached by `EncFile`.
@MainActor
@Observable
final class PassphraseCache {
    static let shared = PassphraseCache()

    private var values: [String: String] = [:]

    func passphrase(for connectionID: String) -> String? {
        values[connectionID]
    }

    func remember(_ passphrase: String, for connectionID: String) {
        guard !passphrase.isEmpty else { return }
        values[connectionID] = passphrase
    }

    func forget(_ connectionID: String) {
        values.removeValue(forKey: connectionID)
    }

    func forgetAll() {
        values.removeAll()
    }
}
