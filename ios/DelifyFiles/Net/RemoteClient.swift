import Foundation

struct TestResult: Sendable {
    let ok: Bool
    let lines: [String]
}

struct RemoteError: LocalizedError, Sendable {
    let status: Int
    let code: String?
    let message: String

    init(status: Int = 0, code: String? = nil, message: String) {
        self.status = status
        self.code = code
        self.message = message
    }

    var errorDescription: String? {
        var text = message
        if status > 0 { text += " (HTTP \(status))" }
        if let code, !code.isEmpty { text += " [\(code)]" }
        return text
    }
}

/// Mirrors `vn.delify.files.data.remote.RemoteClient`.
/// Keys are relative to `Connection.basePath`; folders end with `/`.
protocol RemoteClient: Sendable {
    var connection: Connection { get }

    func list(prefix: String) async throws -> RemoteListing
    func head(key: String) async throws -> Int64
    func getRange(key: String, start: Int64, endInclusive: Int64) async throws -> Data
    func put(fileURL: URL, key: String, sha256Hex: String?) async throws
    func download(key: String, to destination: URL) async throws
    func delete(key: String) async throws
    func mkdir(prefix: String) async throws
    func test() async -> TestResult
}

enum RemoteFactory {
    static func make(_ connection: Connection) throws -> RemoteClient {
        switch connection.type {
        case .s3:
            return S3Client(connection: connection)
        case .webdav:
            return WebDavClient(connection: connection)
        case .telegram:
            throw RemoteError(message: "Telegram (TDLib) chưa được hỗ trợ trên iOS")
        }
    }
}

enum HTTP {
    static func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        do {
            let (data, response) = try await URLSession.shared.data(for: request)
            guard let http = response as? HTTPURLResponse else {
                throw RemoteError(message: "Phản hồi không hợp lệ từ máy chủ")
            }
            return (data, http)
        } catch let error as RemoteError {
            throw error
        } catch {
            throw RemoteError(message: Formatters.humanError(error))
        }
    }

    static func upload(_ request: URLRequest, fromFile fileURL: URL) async throws -> (Data, HTTPURLResponse) {
        do {
            let (data, response) = try await URLSession.shared.upload(for: request, fromFile: fileURL)
            guard let http = response as? HTTPURLResponse else {
                throw RemoteError(message: "Phản hồi không hợp lệ từ máy chủ")
            }
            return (data, http)
        } catch let error as RemoteError {
            throw error
        } catch {
            throw RemoteError(message: Formatters.humanError(error))
        }
    }

    static func download(_ request: URLRequest, to destination: URL) async throws -> HTTPURLResponse {
        do {
            let (temporary, response) = try await URLSession.shared.download(for: request)
            guard let http = response as? HTTPURLResponse else {
                throw RemoteError(message: "Phản hồi không hợp lệ từ máy chủ")
            }
            try FileManager.default.createDirectory(
                at: destination.deletingLastPathComponent(),
                withIntermediateDirectories: true
            )
            if FileManager.default.fileExists(atPath: destination.path) {
                try FileManager.default.removeItem(at: destination)
            }
            try FileManager.default.moveItem(at: temporary, to: destination)
            return http
        } catch let error as RemoteError {
            throw error
        } catch {
            throw RemoteError(message: Formatters.humanError(error))
        }
    }
}

enum HTTPDate {
    private static let rfc1123: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(secondsFromGMT: 0)
        f.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        return f
    }()

    nonisolated(unsafe) private static let iso8601: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()

    nonisolated(unsafe) private static let iso8601NoFraction: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    static func epochMillis(_ value: String?) -> Int64 {
        guard let text = value?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty else {
            return 0
        }
        if let date = iso8601.date(from: text) ?? iso8601NoFraction.date(from: text) {
            return Int64(date.timeIntervalSince1970 * 1000)
        }
        if let date = rfc1123.date(from: text) {
            return Int64(date.timeIntervalSince1970 * 1000)
        }
        return 0
    }
}

enum KeyUtils {
    static func nameFromKey(_ key: String) -> String {
        var trimmed = key
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        return trimmed.split(separator: "/").last.map(String.init) ?? trimmed
    }

    static func parentPrefix(_ prefix: String) -> String {
        guard !prefix.isEmpty else { return "" }
        var trimmed = prefix
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        guard let index = trimmed.lastIndex(of: "/") else { return "" }
        return String(trimmed[...index])
    }

    static func joinPrefix(_ prefix: String, _ name: String) -> String {
        let base = prefix.isEmpty || prefix.hasSuffix("/") ? prefix : prefix + "/"
        return base + name
    }

    static func safeName(_ name: String) -> String {
        name.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "\\", with: "_")
            .replacingOccurrences(of: "\u{0000}", with: "_")
    }

    static func uniqueFileName(_ name: String, in directory: URL) -> String {
        let fm = FileManager.default
        guard fm.fileExists(atPath: directory.appendingPathComponent(name).path) else { return name }
        let ns = name as NSString
        let base = ns.deletingPathExtension
        let ext = ns.pathExtension
        var counter = 2
        while true {
            let candidate = ext.isEmpty ? "\(base) (\(counter))" : "\(base) (\(counter)).\(ext)"
            if !fm.fileExists(atPath: directory.appendingPathComponent(candidate).path) {
                return candidate
            }
            counter += 1
        }
    }

    static func breadcrumbs(_ prefix: String) -> [(String, String)] {
        var result: [(String, String)] = [("Gốc", "")]
        guard !prefix.isEmpty else { return result }
        var accumulated = ""
        let trimmed = prefix.hasSuffix("/") ? String(prefix.dropLast()) : prefix
        for part in trimmed.split(separator: "/") {
            accumulated += String(part) + "/"
            result.append((String(part), accumulated))
        }
        return result
    }
}

enum LocalPaths {
    static var documents: URL {
        let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    static var caches: URL {
        let url = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    static var applicationSupport: URL {
        let url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    static func downloadsFolder(connectionName: String) -> URL {
        let folder = documents
            .appendingPathComponent("Delify Files", isDirectory: true)
            .appendingPathComponent(KeyUtils.safeName(connectionName), isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }

    static func temporaryFile(named name: String) -> URL {
        let folder = caches
            .appendingPathComponent("RemotePreview", isDirectory: true)
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder.appendingPathComponent(KeyUtils.safeName(name))
    }
}
