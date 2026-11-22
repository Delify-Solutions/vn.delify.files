import XCTest
@testable import DelifyFiles

final class EncFileTests: XCTestCase {
    private var tempDirectory: URL!

    override func setUpWithError() throws {
        tempDirectory = FileManager.default.temporaryDirectory
            .appendingPathComponent("EncFileTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDirectory, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        if let tempDirectory {
            try? FileManager.default.removeItem(at: tempDirectory)
        }
    }

    /// Fixture produced with Python `cryptography` using the Kotlin EncFile layout:
    /// PBKDF2-HMAC-SHA256(passphrase, salt, 150000, 32) + AES-GCM, noncePrefix || 00000000.
    private let fixtureBase64 = "WkZFTkMwMDEBAAECAwQFBgcICQoLDA0OD6ChoqOkpaanABAAAAAAAM7L822YS9ETW27DlwfLB3O1S5iIncXrcEkUQdkmuNBWCDJJR2TbekcRhpZHvW0p9IvI1I14rVCWMpD3zuzr8GSZXiLtUWkUvSETa0U4THsMrbNgyx9rUvaPThi5BohToN0D13pEZrlbyI1MQWOurM02ndJHVz83+0ODZeCz5bg="
    private let fixturePlaintext = String(repeating: "Delify Files – EncFile fixture ✓\n", count: 3)
    private let fixturePassphrase = "delify-demo-pass"

    func testCrossLanguageFixtureDecrypts() throws {
        let blob = try XCTUnwrap(Data(base64Encoded: fixtureBase64))
        XCTAssertEqual(blob.count, 167)

        let header = try EncFile.parseHeader(Data(blob.prefix(40)), encryptedSize: Int64(blob.count))
        XCTAssertEqual(header.salt, Data([UInt8](0...15)))
        XCTAssertEqual(header.noncePrefix, Data([0xA0, 0xA1, 0xA2, 0xA3, 0xA4, 0xA5, 0xA6, 0xA7]))
        XCTAssertEqual(header.chunkSize, 1_048_576)
        XCTAssertEqual(header.plainSize, 111)

        let source = tempDirectory.appendingPathComponent("fixture.enc")
        let destination = tempDirectory.appendingPathComponent("fixture.txt")
        try blob.write(to: source)
        try EncFile.decryptFile(
            source: source,
            passphrase: fixturePassphrase,
            destination: destination
        )
        XCTAssertEqual(try String(contentsOf: destination, encoding: .utf8), fixturePlaintext)
    }

    func testHeaderByteLayout() throws {
        let source = tempDirectory.appendingPathComponent("layout.bin")
        try Data(repeating: 0x41, count: 200).write(to: source)
        let encrypted = tempDirectory.appendingPathComponent("layout.bin.enc")
        let result = try EncFile.encryptFile(
            source: source,
            passphrase: "layout-pass",
            destination: encrypted
        )

        let data = try Data(contentsOf: encrypted)
        XCTAssertEqual(data.count, 40 + 200 + 16)
        XCTAssertEqual(String(data: data.prefix(8), encoding: .ascii), "ZFENC001")
        XCTAssertEqual(data[8], 1)
        XCTAssertEqual(data.count - 40, 216)
        let chunkSize = (Int(data[33]) << 24) | (Int(data[34]) << 16) | (Int(data[35]) << 8) | Int(data[36])
        XCTAssertEqual(chunkSize, 1_048_576)
        XCTAssertEqual(Array(data[37..<40]), [0, 0, 0])
        XCTAssertEqual(Int64(data.count), result.encryptedSize)
        XCTAssertEqual(result.sha256Hex, SigV4.sha256Hex(data))

        let header = try EncFile.parseHeader(Data(data.prefix(40)), encryptedSize: Int64(data.count))
        XCTAssertEqual(header.salt.count, 16)
        XCTAssertEqual(header.noncePrefix.count, 8)
        XCTAssertEqual(header.plainSize, 200)
        XCTAssertEqual(header.chunkCount, 1)
    }

    func testRoundTripMultipleChunks() throws {
        let size = 2 * EncFile.chunkSize + 12_345
        var generator = SystemRandomNumberGenerator()
        var bytes = Data(count: size)
        bytes.withUnsafeMutableBytes { buffer in
            var index = 0
            while index < buffer.count {
                let value = UInt8.random(in: 0...255, using: &generator)
                buffer[index] = value
                index += 1
            }
        }
        let source = tempDirectory.appendingPathComponent("large.bin")
        try bytes.write(to: source)
        let encrypted = tempDirectory.appendingPathComponent("large.bin.enc")
        let decrypted = tempDirectory.appendingPathComponent("large.out")

        let result = try EncFile.encryptFile(
            source: source,
            passphrase: "multi-chunk-passphrase",
            destination: encrypted
        )
        let expectedChunks = 3
        XCTAssertEqual(result.encryptedSize, Int64(40 + size + 16 * expectedChunks))

        let header = try EncFile.parseHeader(
            Data(Data(contentsOf: encrypted).prefix(40)),
            encryptedSize: result.encryptedSize
        )
        XCTAssertEqual(header.chunkCount, expectedChunks)
        XCTAssertEqual(header.plainSize, Int64(size))

        var progress: [Int64] = []
        try EncFile.decryptFile(
            source: encrypted,
            passphrase: "multi-chunk-passphrase",
            destination: decrypted,
            progress: { progress.append($0) }
        )
        XCTAssertEqual(try Data(contentsOf: decrypted), bytes)
        XCTAssertEqual(progress.last, Int64(size))
    }

    func testEmptyFileRoundTrip() throws {
        let source = tempDirectory.appendingPathComponent("empty.txt")
        try Data().write(to: source)
        let encrypted = tempDirectory.appendingPathComponent("empty.txt.enc")
        let decrypted = tempDirectory.appendingPathComponent("empty.out")

        let result = try EncFile.encryptFile(
            source: source,
            passphrase: "empty-pass",
            destination: encrypted
        )
        XCTAssertEqual(result.encryptedSize, 56)
        let header = try EncFile.parseHeader(
            Data(Data(contentsOf: encrypted).prefix(40)),
            encryptedSize: result.encryptedSize
        )
        XCTAssertEqual(header.plainSize, 0)
        XCTAssertEqual(header.chunkCount, 1)

        try EncFile.decryptFile(
            source: encrypted,
            passphrase: "empty-pass",
            destination: decrypted
        )
        XCTAssertEqual(try Data(contentsOf: decrypted), Data())
    }

    func testWrongPassphraseFails() throws {
        let source = tempDirectory.appendingPathComponent("secret.txt")
        try Data("secret".utf8).write(to: source)
        let encrypted = tempDirectory.appendingPathComponent("secret.txt.enc")
        _ = try EncFile.encryptFile(
            source: source,
            passphrase: "right",
            destination: encrypted
        )

        XCTAssertThrowsError(try EncFile.decryptFile(
            source: encrypted,
            passphrase: "wrong",
            destination: tempDirectory.appendingPathComponent("secret.out")
        )) { error in
            guard let encError = error as? EncFileError, encError == .wrongPassphrase else {
                return XCTFail("Expected wrongPassphrase, got \(error)")
            }
        }
    }

    func testDisplayNames() {
        XCTAssertTrue(EncFile.isEncrypted("a/b/file.txt.ENC"))
        XCTAssertEqual(EncFile.displayName("folder/file.txt.enc"), "file.txt")
        XCTAssertEqual(EncFile.displayName("folder/plain.txt"), "plain.txt")
        XCTAssertEqual(EncFile.encryptedKey("a.txt"), "a.txt.enc")
        XCTAssertEqual(EncFile.encryptedKey("a.txt.enc"), "a.txt.enc")
    }
}
