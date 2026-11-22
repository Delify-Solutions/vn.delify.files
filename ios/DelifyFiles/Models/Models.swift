import Foundation

enum ProviderType: String, Codable, CaseIterable, Sendable, Hashable {
    case s3 = "S3"
    case webdav = "WEBDAV"
    case telegram = "TELEGRAM"

    var displayName: String {
        switch self {
        case .s3: return "S3 / tương thích S3"
        case .webdav: return "WebDAV"
        case .telegram: return "Telegram"
        }
    }

    var shortName: String {
        switch self {
        case .s3: return "S3"
        case .webdav: return "WebDAV"
        case .telegram: return "Telegram"
        }
    }

    var isSupported: Bool { self != .telegram }
}

/// Mirrors `vn.delify.files.data.Connection`. The JSON keys intentionally match the Android
/// implementation so a connections payload can be moved between platforms.
struct Connection: Identifiable, Hashable, Sendable, Codable {
    var id: String
    var name: String
    var type: ProviderType
    var endpoint: String
    var bucket: String
    var accessKey: String
    var secretKey: String
    var sessionToken: String
    var region: String
    var basePath: String
    var pathStyle: Bool
    var encryptUploads: Bool
    /// Delify-specific: remembers which provider preset produced this connection.
    var presetId: String

    init(
        id: String = UUID().uuidString,
        name: String = "",
        type: ProviderType = .s3,
        endpoint: String = "",
        bucket: String = "",
        accessKey: String = "",
        secretKey: String = "",
        sessionToken: String = "",
        region: String = "",
        basePath: String = "",
        pathStyle: Bool = true,
        encryptUploads: Bool = false,
        presetId: String = ""
    ) {
        self.id = id
        self.name = name
        self.type = type
        self.endpoint = endpoint
        self.bucket = bucket
        self.accessKey = accessKey
        self.secretKey = secretKey
        self.sessionToken = sessionToken
        self.region = region
        self.basePath = basePath
        self.pathStyle = pathStyle
        self.encryptUploads = encryptUploads
        self.presetId = presetId
    }

    private enum CodingKeys: String, CodingKey {
        case id, name, type, endpoint, bucket, accessKey, secretKey, sessionToken
        case region, basePath, pathStyle, encryptUploads, presetId
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        let rawType = try c.decodeIfPresent(String.self, forKey: .type) ?? ProviderType.s3.rawValue
        type = ProviderType(rawValue: rawType.uppercased()) ?? .s3
        endpoint = try c.decodeIfPresent(String.self, forKey: .endpoint) ?? ""
        bucket = try c.decodeIfPresent(String.self, forKey: .bucket) ?? ""
        accessKey = try c.decodeIfPresent(String.self, forKey: .accessKey) ?? ""
        secretKey = try c.decodeIfPresent(String.self, forKey: .secretKey) ?? ""
        sessionToken = try c.decodeIfPresent(String.self, forKey: .sessionToken) ?? ""
        region = try c.decodeIfPresent(String.self, forKey: .region) ?? ""
        basePath = try c.decodeIfPresent(String.self, forKey: .basePath) ?? ""
        pathStyle = try c.decodeIfPresent(Bool.self, forKey: .pathStyle) ?? true
        encryptUploads = try c.decodeIfPresent(Bool.self, forKey: .encryptUploads) ?? false
        presetId = try c.decodeIfPresent(String.self, forKey: .presetId) ?? ""
    }

    var requiresBucket: Bool { type == .s3 }
}

struct RemoteEntry: Identifiable, Hashable, Sendable {
    let key: String
    let name: String
    let isDir: Bool
    let size: Int64
    let lastModified: Int64

    var id: String { key + (isDir ? "/" : "") }
    var isEncrypted: Bool { !isDir && EncFile.isEncrypted(key) }
    var displayName: String { isDir ? name : EncFile.displayName(key) }
    var displaySize: String { isDir ? "—" : Formatters.bytes(size) }
    var displayDate: String { Formatters.date(epochMillis: lastModified) }
}

struct RemoteListing: Sendable {
    let entries: [RemoteEntry]
    let truncated: Bool

    init(entries: [RemoteEntry], truncated: Bool = false) {
        self.entries = entries
        self.truncated = truncated
    }
}

struct StoragePreset: Identifiable, Hashable, Sendable {
    let id: String
    let title: String
    let type: ProviderType
    let category: String
    let iconText: String
    let colorArgb: UInt32
    let endpoint: String
    let region: String
    let pathStyle: Bool
    let basePath: String
    let hint: String

    init(
        id: String,
        title: String,
        type: ProviderType,
        category: String,
        iconText: String,
        colorArgb: UInt32,
        endpoint: String = "",
        region: String = "",
        pathStyle: Bool = true,
        basePath: String = "",
        hint: String = ""
    ) {
        self.id = id
        self.title = title
        self.type = type
        self.category = category
        self.iconText = iconText
        self.colorArgb = colorArgb
        self.endpoint = endpoint
        self.region = region
        self.pathStyle = pathStyle
        self.basePath = basePath
        self.hint = hint
    }

    var isSupported: Bool { type.isSupported }

    func makeConnection() -> Connection {
        Connection(
            name: title,
            type: type,
            endpoint: endpoint,
            region: region,
            basePath: basePath,
            pathStyle: pathStyle,
            presetId: id
        )
    }
}
