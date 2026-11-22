import Foundation
import CryptoKit
import CommonCrypto

/// Plaintext vault manifest. The complete JSON document is encrypted before it leaves
/// the device; the server stores only ciphertext.
struct VaultManifest: Codable, Sendable, Equatable {
    var version: Int
    var updatedAt: Int64
    var nodes: [VaultNode]

    private enum CodingKeys: String, CodingKey {
        case version, updatedAt, nodes
    }

    init(version: Int = VaultCrypto.manifestVersion, updatedAt: Int64 = 0, nodes: [VaultNode] = []) {
        self.version = version
        self.updatedAt = updatedAt
        self.nodes = nodes
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        version = try c.decodeIfPresent(Int.self, forKey: .version) ?? VaultCrypto.manifestVersion
        updatedAt = try c.decodeIfPresent(Int64.self, forKey: .updatedAt) ?? 0
        nodes = try c.decodeIfPresent([VaultNode].self, forKey: .nodes) ?? []
    }
}

/// A single file or folder in the vault tree. Deleted entries stay as tombstones.
struct VaultNode: Codable, Sendable, Equatable, Hashable, Identifiable {
    static let kindFolder = "folder"
    static let kindFile = "file"

    var id: String
    var parentId: String?
    var name: String
    var kind: String
    var size: Int64
    var mime: String?
    var objectId: String?
    var storage: String
    var encrypted: Bool
    var createdAt: Int64
    var updatedAt: Int64
    var deletedAt: Int64?

    private enum CodingKeys: String, CodingKey {
        case id, parentId, name, kind, size, mime, objectId, storage
        case encrypted, createdAt, updatedAt, deletedAt
    }

    init(
        id: String,
        parentId: String? = nil,
        name: String,
        kind: String,
        size: Int64 = 0,
        mime: String? = nil,
        objectId: String? = nil,
        storage: String = "sync",
        encrypted: Bool = true,
        createdAt: Int64 = 0,
        updatedAt: Int64 = 0,
        deletedAt: Int64? = nil
    ) {
        self.id = id
        self.parentId = parentId
        self.name = name
        self.kind = kind
        self.size = size
        self.mime = mime
        self.objectId = objectId
        self.storage = storage
        self.encrypted = encrypted
        self.createdAt = createdAt
        self.updatedAt = updatedAt
        self.deletedAt = deletedAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString
        parentId = try c.decodeIfPresent(String.self, forKey: .parentId)
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        kind = try c.decodeIfPresent(String.self, forKey: .kind) ?? Self.kindFile
        size = try c.decodeIfPresent(Int64.self, forKey: .size) ?? 0
        mime = try c.decodeIfPresent(String.self, forKey: .mime)
        objectId = try c.decodeIfPresent(String.self, forKey: .objectId)
        storage = try c.decodeIfPresent(String.self, forKey: .storage) ?? "sync"
        encrypted = try c.decodeIfPresent(Bool.self, forKey: .encrypted) ?? true
        createdAt = try c.decodeIfPresent(Int64.self, forKey: .createdAt) ?? 0
        updatedAt = try c.decodeIfPresent(Int64.self, forKey: .updatedAt) ?? 0
        deletedAt = try c.decodeIfPresent(Int64.self, forKey: .deletedAt)
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(id, forKey: .id)
        if let parentId {
            try c.encode(parentId, forKey: .parentId)
        } else {
            try c.encodeNil(forKey: .parentId)
        }
        try c.encode(name, forKey: .name)
        try c.encode(kind, forKey: .kind)
        try c.encode(size, forKey: .size)
        if let mime {
            try c.encode(mime, forKey: .mime)
        } else {
            try c.encodeNil(forKey: .mime)
        }
        if let objectId {
            try c.encode(objectId, forKey: .objectId)
        } else {
            try c.encodeNil(forKey: .objectId)
        }
        try c.encode(storage, forKey: .storage)
        try c.encode(encrypted, forKey: .encrypted)
        try c.encode(createdAt, forKey: .createdAt)
        try c.encode(updatedAt, forKey: .updatedAt)
        if let deletedAt {
            try c.encode(deletedAt, forKey: .deletedAt)
        } else {
            try c.encodeNil(forKey: .deletedAt)
        }
    }

    var isFolder: Bool { kind == Self.kindFolder }
    var isTombstone: Bool { deletedAt != nil }
}

enum VaultCryptoError: Error, LocalizedError, Sendable, Equatable {
    case emptySalt
    case invalidIterations
    case wrongPassphrase
    case truncatedManifest
    case invalidManifest(String)

    var errorDescription: String? {
        switch self {
        case .emptySalt:
            return "Vault salt không hợp lệ"
        case .invalidIterations:
            return "Số vòng PBKDF2 không hợp lệ"
        case .wrongPassphrase:
            return "Cụm mật khẩu vault không đúng hoặc manifest đã bị hỏng"
        case .truncatedManifest:
            return "Manifest đã mã hoá bị cắt ngắn"
        case .invalidManifest(let detail):
            return "Manifest không hợp lệ: \(detail)"
        }
    }
}

/// Client-side vault cryptography.
///
/// - Vault key: `PBKDF2-HMAC-SHA256(passphrase, vaultSalt, 210_000, 32 bytes)`.
/// - Manifest: `nonce (12 bytes) || AES-256-GCM ciphertext || 16-byte tag`.
///
/// The salt is public account metadata. The passphrase never leaves the device and is
/// never persisted, so losing it makes the vault unrecoverable.
enum VaultCrypto {
    static let defaultIterations = 210_000
    static let saltSize = 16
    static let keyByteCount = 32
    static let nonceSize = 12
    static let tagByteCount = 16
    static let manifestVersion = 1

    static func generateSalt(size: Int = saltSize) -> Data {
        var generator = SystemRandomNumberGenerator()
        return Data((0..<size).map { _ in UInt8.random(in: 0...255, using: &generator) })
    }

    static func deriveKey(
        passphrase: String,
        salt: Data,
        iterations: Int = defaultIterations
    ) throws -> SymmetricKey {
        guard !salt.isEmpty else { throw VaultCryptoError.emptySalt }
        guard iterations > 0 else { throw VaultCryptoError.invalidIterations }

        let password = Array(passphrase.utf8)
        var derived = Data(count: keyByteCount)
        let status = derived.withUnsafeMutableBytes { output in
            salt.withUnsafeBytes { saltBytes in
                password.withUnsafeBytes { passwordBytes in
                    CCKeyDerivationPBKDF(
                        CCPBKDFAlgorithm(kCCPBKDF2),
                        passwordBytes.baseAddress?.assumingMemoryBound(to: Int8.self),
                        password.count,
                        saltBytes.bindMemory(to: UInt8.self).baseAddress,
                        salt.count,
                        CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),
                        UInt32(iterations),
                        output.bindMemory(to: UInt8.self).baseAddress,
                        keyByteCount
                    )
                }
            }
        }
        guard status == kCCSuccess else {
            throw VaultCryptoError.invalidManifest("PBKDF2 thất bại (mã \(status))")
        }
        return SymmetricKey(data: derived)
    }

    static func encryptManifest(_ manifest: VaultManifest, key: SymmetricKey) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        let plaintext = try encoder.encode(manifest)
        return try encrypt(plaintext, key: key)
    }

    static func decryptManifest(_ ciphertext: Data, key: SymmetricKey) throws -> VaultManifest {
        let plaintext = try decrypt(ciphertext, key: key)
        do {
            return try JSONDecoder().decode(VaultManifest.self, from: plaintext)
        } catch {
            throw VaultCryptoError.invalidManifest(error.localizedDescription)
        }
    }

    static func encryptManifest(
        _ manifest: VaultManifest,
        passphrase: String,
        salt: Data
    ) throws -> Data {
        try encryptManifest(manifest, key: deriveKey(passphrase: passphrase, salt: salt))
    }

    static func decryptManifest(
        _ ciphertext: Data,
        passphrase: String,
        salt: Data
    ) throws -> VaultManifest {
        try decryptManifest(ciphertext, key: deriveKey(passphrase: passphrase, salt: salt))
    }

    /// AES-256-GCM with a fresh random 12-byte nonce. Output is
    /// `nonce || ciphertext || tag`, exactly the format used by the Kotlin core.
    static func encrypt(_ plaintext: Data, key: SymmetricKey) throws -> Data {
        let sealed = try AES.GCM.seal(plaintext, using: key)
        guard let combined = sealed.combined else {
            throw VaultCryptoError.invalidManifest("AES-GCM không tạo được combined box")
        }
        return combined
    }

    static func decrypt(_ ciphertext: Data, key: SymmetricKey) throws -> Data {
        guard ciphertext.count >= nonceSize + tagByteCount else {
            throw VaultCryptoError.truncatedManifest
        }
        do {
            let box = try AES.GCM.SealedBox(combined: ciphertext)
            return try AES.GCM.open(box, using: key)
        } catch {
            throw VaultCryptoError.wrongPassphrase
        }
    }
}
