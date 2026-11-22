import Foundation
import Observation

@MainActor
@Observable
final class RemoteBrowserModel {
    let connection: Connection
    let client: RemoteClient?
    let initError: String?

    private(set) var prefix = ""
    private(set) var entries: [RemoteEntry] = []
    private(set) var truncated = false
    private(set) var isLoading = false
    private(set) var isBusy = false
    private(set) var busyLabel = ""
    var errorMessage: String?

    init(connection: Connection) {
        self.connection = connection
        do {
            self.client = try RemoteFactory.make(connection)
            self.initError = nil
        } catch {
            self.client = nil
            self.initError = Formatters.humanError(error)
        }
    }

    var breadcrumbs: [(title: String, prefix: String)] {
        KeyUtils.breadcrumbs(prefix)
    }

    var currentFolderName: String {
        prefix.isEmpty ? "Gốc" : KeyUtils.nameFromKey(prefix)
    }

    func load(prefix newPrefix: String? = nil) async {
        guard let client else {
            errorMessage = initError ?? "Chưa cấu hình kết nối"
            return
        }
        var target = newPrefix ?? prefix
        if !target.isEmpty && !target.hasSuffix("/") { target += "/" }
        isLoading = true
        defer { isLoading = false }
        do {
            let listing = try await client.list(prefix: target)
            prefix = target
            entries = listing.entries.sorted {
                if $0.isDir != $1.isDir { return $0.isDir }
                return $0.displayName.localizedStandardCompare($1.displayName) == .orderedAscending
            }
            truncated = listing.truncated
            errorMessage = nil
        } catch {
            errorMessage = Formatters.humanError(error)
        }
    }

    func goUp() async {
        guard !prefix.isEmpty else { return }
        await load(prefix: KeyUtils.parentPrefix(prefix))
    }

    func createFolder(named rawName: String) async -> Bool {
        guard let client else { return false }
        let name = KeyUtils.safeName(rawName)
        guard !name.isEmpty else {
            errorMessage = "Tên thư mục không được để trống"
            return false
        }
        let key = KeyUtils.joinPrefix(prefix, name)
        isBusy = true
        busyLabel = "Đang tạo thư mục…"
        defer { isBusy = false; busyLabel = "" }
        do {
            try await client.mkdir(prefix: key.hasSuffix("/") ? key : key + "/")
            await load(prefix: prefix)
            return true
        } catch {
            errorMessage = "Không tạo được thư mục: \(Formatters.humanError(error))"
            return false
        }
    }

    func upload(localURL: URL, encrypt: Bool, passphrase: String) async -> Bool {
        guard let client else { return false }
        let name = KeyUtils.safeName(localURL.lastPathComponent)
        guard !name.isEmpty else {
            errorMessage = "Tên tệp không hợp lệ"
            return false
        }
        let remoteName = encrypt ? EncFile.encryptedKey(name) : name
        let key = KeyUtils.joinPrefix(prefix, remoteName)
        isBusy = true
        defer { isBusy = false; busyLabel = "" }

        var uploadURL = localURL
        var temporaryURL: URL?
        var sha256: String?

        do {
            if encrypt {
                guard !passphrase.isEmpty else {
                    throw RemoteError(message: "Cần nhập mã khoá để mã hoá tệp")
                }
                busyLabel = "Đang mã hoá \(name)…"
                let temp = LocalPaths.temporaryFile(named: remoteName)
                let result = try await Task.detached(priority: .userInitiated) {
                    try EncFile.encryptFile(
                        source: localURL,
                        passphrase: passphrase,
                        destination: temp
                    )
                }.value
                uploadURL = result.url
                temporaryURL = result.url
                sha256 = result.sha256Hex
            } else if connection.type == .s3 {
                busyLabel = "Đang tính SHA-256…"
                let source = localURL
                sha256 = try await Task.detached(priority: .userInitiated) {
                    try S3Client.sha256OfFile(source)
                }.value
            }

            busyLabel = "Đang tải lên \(remoteName)…"
            try await client.put(fileURL: uploadURL, key: key, sha256Hex: sha256)
            if let temporaryURL { try? FileManager.default.removeItem(at: temporaryURL) }
            await load(prefix: prefix)
            return true
        } catch {
            if let temporaryURL { try? FileManager.default.removeItem(at: temporaryURL) }
            errorMessage = "Tải lên thất bại: \(Formatters.humanError(error))"
            return false
        }
    }

    func download(entry: RemoteEntry, passphrase: String?) async -> URL? {
        guard let client else { return nil }
        let folder = LocalPaths.downloadsFolder(connectionName: connection.name)
        let name = KeyUtils.uniqueFileName(entry.displayName, in: folder)
        let destination = folder.appendingPathComponent(name)
        isBusy = true
        busyLabel = entry.isEncrypted ? "Đang giải mã…" : "Đang tải xuống…"
        defer { isBusy = false; busyLabel = "" }
        do {
            if entry.isEncrypted {
                guard let passphrase, !passphrase.isEmpty else {
                    throw EncFileError.wrongPassphrase
                }
                try await EncFile.decryptRemote(
                    remote: client,
                    key: entry.key,
                    passphrase: passphrase,
                    destination: destination
                )
            } else {
                try await client.download(key: entry.key, to: destination)
            }
            return destination
        } catch {
            try? FileManager.default.removeItem(at: destination)
            errorMessage = "Tải xuống thất bại: \(Formatters.humanError(error))"
            return nil
        }
    }

    func delete(entry: RemoteEntry) async -> Bool {
        guard let client else { return false }
        isBusy = true
        busyLabel = "Đang xoá…"
        defer { isBusy = false; busyLabel = "" }
        do {
            try await client.delete(key: entry.key)
            await load(prefix: prefix)
            return true
        } catch {
            errorMessage = "Xoá thất bại: \(Formatters.humanError(error))"
            return false
        }
    }


}
