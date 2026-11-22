import Foundation
import CryptoKit
import CommonCrypto

struct EncHeader: Sendable, Equatable {
    let salt: Data
    let noncePrefix: Data
    let chunkSize: Int
    let encryptedSize: Int64

    var plainSize: Int64 {
        let payload = encryptedSize - Int64(EncFile.headerSize)
        if payload <= 0 { return 0 }
        return max(0, payload - 16 * Int64(chunkCount))
    }

    var chunkCount: Int {
        let payload = encryptedSize - Int64(EncFile.headerSize)
        if payload <= 0 { return 1 }
        let perChunk = Int64(chunkSize) + 16
        let count = (payload + perChunk - 1) / perChunk
        return Int(min(max(count, 1), Int64(Int.max)))
    }

    func chunkCipherStart(_ index: Int) -> Int64 {
        Int64(EncFile.headerSize) + Int64(index) * (Int64(chunkSize) + 16)
    }

    func chunkCipherLength(_ index: Int) -> Int64 {
        let start = chunkCipherStart(index)
        if index == chunkCount - 1 {
            return max(0, encryptedSize - start)
        }
        return Int64(chunkSize) + 16
    }
}

struct EncryptResult: Sendable {
    let url: URL
    let sha256Hex: String
    let encryptedSize: Int64
}

enum EncFileError: LocalizedError, Sendable, Equatable {
    case invalidFile
    case unsupportedVersion
    case wrongPassphrase
    case previewTooLarge(Int64)
    case missingData

    var errorDescription: String? {
        switch self {
        case .invalidFile: return "Tệp mã hoá không hợp lệ"
        case .unsupportedVersion: return "Phiên bản mã hoá không hỗ trợ"
        case .wrongPassphrase: return "Sai mã khoá"
        case .previewTooLarge(let size):
            return "Tệp quá lớn để xem trước (\(Formatters.bytes(size)))"
        case .missingData: return "Không đọc được dữ liệu tệp"
        }
    }
}

/// Byte-compatible port of `core/src/main/kotlin/vn/delify/files/crypto/EncFile.kt`.
///
/// Layout:
///   `ZFENC001` (8) | version 1 (1) | salt (16) | noncePrefix (8) | chunkSize BE (4) | 0 0 0 (3)
/// Key: PBKDF2-HMAC-SHA256(passphrase, salt, 150_000, 32 bytes).
/// Payload: AES-GCM chunks, 12-byte nonce = noncePrefix || UInt32BE(index), tag appended.
enum EncFile {
    static let headerSize = 40
    static let chunkSize = 1 << 20
    static let suffix = ".enc"

    private static let magic = "ZFENC001"
    private static let version: UInt8 = 1
    private static let saltSize = 16
    private static let noncePrefixSize = 8
    private static let pbkdf2Iterations = 150_000
    private static let keyBits = 256

    // MARK: - Names

    static func isEncrypted(_ key: String) -> Bool {
        key.lowercased().hasSuffix(suffix)
    }

    static func encryptedKey(_ key: String) -> String {
        isEncrypted(key) ? key : key + suffix
    }

    static func displayName(_ key: String) -> String {
        var name = key.split(separator: "/", omittingEmptySubsequences: false).last.map(String.init) ?? key
        if isEncrypted(name) { name = String(name.dropLast(suffix.count)) }
        return name.isEmpty ? key : name
    }

    // MARK: - Header

    static func parseHeader(_ bytes: Data, encryptedSize: Int64) throws -> EncHeader {
        guard bytes.count >= headerSize, encryptedSize >= Int64(headerSize) else {
            throw EncFileError.invalidFile
        }
        let start = bytes.startIndex
        let magicBytes = bytes.subdata(in: start..<start + 8)
        guard String(data: magicBytes, encoding: .ascii) == magic else {
            throw EncFileError.invalidFile
        }
        guard bytes[start + 8] == version else {
            throw EncFileError.unsupportedVersion
        }
        let salt = bytes.subdata(in: start + 9..<start + 9 + saltSize)
        let prefixStart = start + 9 + saltSize
        let noncePrefix = bytes.subdata(in: prefixStart..<prefixStart + noncePrefixSize)
        let sizeStart = prefixStart + noncePrefixSize
        var chunk = Int64(0)
        for offset in 0..<4 {
            chunk = (chunk << 8) | Int64(bytes[sizeStart + offset])
        }
        guard chunk > 0, chunk <= Int64(Int.max) else {
            throw EncFileError.invalidFile
        }
        return EncHeader(
            salt: salt,
            noncePrefix: noncePrefix,
            chunkSize: Int(chunk),
            encryptedSize: encryptedSize
        )
    }

    static func buildHeader(salt: Data, noncePrefix: Data, chunkSize: Int) -> Data {
        var data = Data()
        data.append(contentsOf: magic.utf8)
        data.append(version)
        data.append(salt)
        data.append(noncePrefix)
        let size = UInt32(chunkSize)
        data.append(UInt8((size >> 24) & 0xFF))
        data.append(UInt8((size >> 16) & 0xFF))
        data.append(UInt8((size >> 8) & 0xFF))
        data.append(UInt8(size & 0xFF))
        data.append(contentsOf: [0, 0, 0])
        return data
    }

    // MARK: - Keys

    private final class KeyCache: @unchecked Sendable {
        private let lock = NSLock()
        private var values: [String: SymmetricKey] = [:]

        func get(_ key: String) -> SymmetricKey? {
            lock.lock()
            defer { lock.unlock() }
            return values[key]
        }

        func set(_ key: String, _ value: SymmetricKey) {
            lock.lock()
            defer { lock.unlock() }
            values[key] = value
        }
    }

    private static let keyCache = KeyCache()

    static func deriveKey(passphrase: String, salt: Data) -> SymmetricKey {
        let cacheKey = passphrase + ":" + salt.base64EncodedString()
        if let cached = keyCache.get(cacheKey) { return cached }

        let password = Array(passphrase.utf8)
        let derivedLength = keyBits / 8
        var derived = [UInt8](repeating: 0, count: derivedLength)
        let status = derived.withUnsafeMutableBytes { derivedBuffer -> Int32 in
            salt.withUnsafeBytes { saltBuffer -> Int32 in
                password.withUnsafeBytes { passwordBuffer -> Int32 in
                    CCKeyDerivationPBKDF(
                        CCPBKDFAlgorithm(kCCPBKDF2),
                        passwordBuffer.baseAddress?.assumingMemoryBound(to: Int8.self),
                        password.count,
                        saltBuffer.baseAddress?.assumingMemoryBound(to: UInt8.self),
                        salt.count,
                        CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),
                        UInt32(pbkdf2Iterations),
                        derivedBuffer.baseAddress?.assumingMemoryBound(to: UInt8.self),
                        derivedLength
                    )
                }
            }
        }
        guard status == kCCSuccess else {
            // PBKDF2 with fixed parameters cannot fail at runtime; return an unusable key.
            return SymmetricKey(size: .bits256)
        }
        let key = SymmetricKey(data: Data(derived))
        keyCache.set(cacheKey, key)
        return key
    }

    // MARK: - Chunk crypto

    private static func nonce(prefix: Data, index: Int) -> Data {
        var data = prefix
        let value = UInt32(truncatingIfNeeded: index)
        data.append(UInt8((value >> 24) & 0xFF))
        data.append(UInt8((value >> 16) & 0xFF))
        data.append(UInt8((value >> 8) & 0xFF))
        data.append(UInt8(value & 0xFF))
        return data
    }

    static func encryptChunk(_ plain: Data, index: Int, key: SymmetricKey, header: EncHeader) throws -> Data {
        let nonceData = nonce(prefix: header.noncePrefix, index: index)
        let nonce = try AES.GCM.Nonce(data: nonceData)
        let sealed = try AES.GCM.seal(plain, using: key, nonce: nonce)
        var output = sealed.ciphertext
        output.append(sealed.tag)
        return output
    }

    static func decryptChunk(_ cipher: Data, index: Int, key: SymmetricKey, header: EncHeader) throws -> Data {
        guard cipher.count >= 16 else { throw EncFileError.wrongPassphrase }
        let nonceData = nonce(prefix: header.noncePrefix, index: index)
        let nonce = try AES.GCM.Nonce(data: nonceData)
        let tag = cipher.suffix(16)
        let body = cipher.prefix(cipher.count - 16)
        do {
            let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: body, tag: tag)
            return try AES.GCM.open(box, using: key)
        } catch {
            throw EncFileError.wrongPassphrase
        }
    }

    // MARK: - Local encryption

    @discardableResult
    static func encryptFile(
        source: URL,
        passphrase: String,
        destination: URL,
        progress: ((Int64) -> Void)? = nil
    ) throws -> EncryptResult {
        let salt = randomBytes(saltSize)
        let prefix = randomBytes(noncePrefixSize)
        let header = EncHeader(salt: salt, noncePrefix: prefix, chunkSize: chunkSize, encryptedSize: 0)
        let key = deriveKey(passphrase: passphrase, salt: salt)

        try FileManager.default.createDirectory(
            at: destination.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        FileManager.default.createFile(atPath: destination.path, contents: nil)
        guard let output = try? FileHandle(forWritingTo: destination) else {
            throw EncFileError.missingData
        }
        defer { try? output.close() }

        let headerBytes = buildHeader(salt: salt, noncePrefix: prefix, chunkSize: chunkSize)
        try output.write(contentsOf: headerBytes)
        var hasher = SHA256()
        hasher.update(data: headerBytes)

        guard let input = try? FileHandle(forReadingFrom: source) else {
            throw EncFileError.missingData
        }
        defer { try? input.close() }

        var index = 0
        var plainDone: Int64 = 0
        var totalWritten = Int64(headerBytes.count)
        var eof = false
        while !eof {
            var buffer = Data()
            while buffer.count < EncFile.chunkSize {
                let remaining = EncFile.chunkSize - buffer.count
                guard let part = try input.read(upToCount: remaining), !part.isEmpty else {
                    eof = true
                    break
                }
                buffer.append(part)
            }
            if buffer.isEmpty && index > 0 { break }
            let cipher = try encryptChunk(buffer, index: index, key: key, header: header)
            try output.write(contentsOf: cipher)
            hasher.update(data: cipher)
            totalWritten += Int64(cipher.count)
            plainDone += Int64(buffer.count)
            progress?(plainDone)
            index += 1
            if eof { break }
        }

        let digest = hasher.finalize()
        try output.synchronize()
        return EncryptResult(
            url: destination,
            sha256Hex: digest.map { String(format: "%02x", $0) }.joined(),
            encryptedSize: totalWritten
        )
    }

    static func decryptFile(
        source: URL,
        passphrase: String,
        destination: URL,
        progress: ((Int64) -> Void)? = nil
    ) throws {
        guard let input = try? FileHandle(forReadingFrom: source) else {
            throw EncFileError.missingData
        }
        defer { try? input.close() }
        let attributes = try FileManager.default.attributesOfItem(atPath: source.path)
        let size = (attributes[.size] as? NSNumber)?.int64Value ?? 0
        let headerBytes = try readExactly(input, count: headerSize)
        let header = try parseHeader(headerBytes, encryptedSize: size)
        let key = deriveKey(passphrase: passphrase, salt: header.salt)

        try FileManager.default.createDirectory(
            at: destination.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        FileManager.default.createFile(atPath: destination.path, contents: nil)
        guard let output = try? FileHandle(forWritingTo: destination) else {
            throw EncFileError.missingData
        }
        defer { try? output.close() }

        var done: Int64 = 0
        for index in 0..<header.chunkCount {
            try input.seek(toOffset: UInt64(header.chunkCipherStart(index)))
            let length = Int(header.chunkCipherLength(index))
            let cipher = try readExactly(input, count: length)
            let plain = try decryptChunk(cipher, index: index, key: key, header: header)
            try output.write(contentsOf: plain)
            done += Int64(plain.count)
            progress?(done)
        }
        try output.synchronize()
    }

    // MARK: - Remote

    static func readHeader(remote: RemoteClient, key: String) async throws -> (EncHeader, Int64) {
        let size = try await remote.head(key: key)
        guard size >= Int64(headerSize) else { throw EncFileError.invalidFile }
        let bytes = try await remote.getRange(key: key, start: 0, endInclusive: Int64(headerSize - 1))
        return (try parseHeader(bytes, encryptedSize: size), size)
    }

    static func checkPassphrase(remote: RemoteClient, key: String, passphrase: String) async throws -> Bool {
        let (header, _) = try await readHeader(remote: remote, key: key)
        let secret = deriveKey(passphrase: passphrase, salt: header.salt)
        let start = header.chunkCipherStart(0)
        let length = header.chunkCipherLength(0)
        guard length > 0 else { return false }
        let cipher = try await remote.getRange(
            key: key,
            start: start,
            endInclusive: start + length - 1
        )
        do {
            _ = try decryptChunk(cipher, index: 0, key: secret, header: header)
            return true
        } catch EncFileError.wrongPassphrase {
            return false
        }
    }

    static func decryptRemote(
        remote: RemoteClient,
        key: String,
        passphrase: String,
        destination: URL,
        progress: ((Int64) -> Void)? = nil
    ) async throws {
        let (header, _) = try await readHeader(remote: remote, key: key)
        let secret = deriveKey(passphrase: passphrase, salt: header.salt)

        try FileManager.default.createDirectory(
            at: destination.deletingLastPathComponent(),
            withIntermediateDirectories: true
        )
        FileManager.default.createFile(atPath: destination.path, contents: nil)
        guard let output = try? FileHandle(forWritingTo: destination) else {
            throw EncFileError.missingData
        }
        defer { try? output.close() }

        var done: Int64 = 0
        for index in 0..<header.chunkCount {
            let start = header.chunkCipherStart(index)
            let length = header.chunkCipherLength(index)
            guard length > 0 else { continue }
            let cipher = try await remote.getRange(
                key: key,
                start: start,
                endInclusive: start + length - 1
            )
            let plain = try decryptChunk(cipher, index: index, key: secret, header: header)
            try output.write(contentsOf: plain)
            done += Int64(plain.count)
            progress?(done)
        }
        try output.synchronize()
    }

    static func decryptRemoteToData(
        remote: RemoteClient,
        key: String,
        passphrase: String,
        maxBytes: Int64 = 96 * 1024 * 1024
    ) async throws -> Data {
        let (header, _) = try await readHeader(remote: remote, key: key)
        guard header.plainSize <= maxBytes else {
            throw EncFileError.previewTooLarge(header.plainSize)
        }
        let secret = deriveKey(passphrase: passphrase, salt: header.salt)
        var output = Data()
        output.reserveCapacity(Int(header.plainSize))
        for index in 0..<header.chunkCount {
            let start = header.chunkCipherStart(index)
            let length = header.chunkCipherLength(index)
            guard length > 0 else { continue }
            let cipher = try await remote.getRange(
                key: key,
                start: start,
                endInclusive: start + length - 1
            )
            output.append(try decryptChunk(cipher, index: index, key: secret, header: header))
        }
        return output
    }

    static func plainSizeOf(remote: RemoteClient, key: String) async throws -> Int64 {
        let (header, _) = try await readHeader(remote: remote, key: key)
        return header.plainSize
    }

    // MARK: - Helpers

    private static func randomBytes(_ count: Int) -> Data {
        var generator = SystemRandomNumberGenerator()
        var data = Data()
        data.reserveCapacity(count)
        for _ in 0..<count {
            data.append(UInt8.random(in: 0...255, using: &generator))
        }
        return data
    }

    private static func readExactly(_ handle: FileHandle, count: Int) throws -> Data {
        var data = Data()
        data.reserveCapacity(count)
        while data.count < count {
            guard let part = try handle.read(upToCount: count - data.count), !part.isEmpty else {
                break
            }
            data.append(part)
        }
        return data
    }
}
