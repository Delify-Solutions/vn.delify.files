import XCTest
import CryptoKit
@testable import DelifyFiles

final class VaultCryptoTests: XCTestCase {
    private let passphrase = "correct horse battery staple"
    private let salt = Data((0..<16).map(UInt8.init))

    func testPBKDF2MatchesReferenceVector() throws {
        let key = try VaultCrypto.deriveKey(
            passphrase: "password",
            salt: Data("salt".utf8),
            iterations: 210_000
        )
        let hex = key.withUnsafeBytes { bytes in
            bytes.map { String(format: "%02x", $0) }.joined()
        }
        XCTAssertEqual(
            hex,
            "9d5f68774306eaee6c79c5b4d3a263907f81c55d4daa1c50585e1e849065e090"
        )
    }

    /// Cross-language vector produced by Java's
    /// `PBKDF2WithHmacSHA256`/`PBEKeySpec` (the Kotlin core uses the same JCE
    /// implementation), including a non-ASCII Vietnamese passphrase.
    func testPBKDF2MatchesJavaKotlinUnicodeVector() throws {
        let unicodeSalt = Data((0..<16).map { UInt8(($0 * 7 + 3) & 0xFF) })
        let key = try VaultCrypto.deriveKey(
            passphrase: "mật-khẩu-vault-123",
            salt: unicodeSalt,
            iterations: 210_000
        )
        let hex = key.withUnsafeBytes { bytes in
            bytes.map { String(format: "%02x", $0) }.joined()
        }
        XCTAssertEqual(
            hex,
            "02d378c3790bca98e11deeecda41f31ea8b96580b64a164df9b5bc6938b1ef5c"
        )
    }

    func testManifestRoundTripAndCiphertextHidesNames() throws {
        let manifest = VaultManifest(
            updatedAt: 1_730_000_000_000,
            nodes: [
                VaultNode(
                    id: "folder-id",
                    name: "Tài liệu",
                    kind: VaultNode.kindFolder,
                    createdAt: 10,
                    updatedAt: 20
                ),
                VaultNode(
                    id: "file-id",
                    parentId: "folder-id",
                    name: "secret.txt",
                    kind: VaultNode.kindFile,
                    size: 42,
                    mime: "text/plain",
                    objectId: String(repeating: "a", count: 64),
                    createdAt: 10,
                    updatedAt: 20
                ),
            ]
        )
        let key = try VaultCrypto.deriveKey(passphrase: passphrase, salt: salt)
        let ciphertext = try VaultCrypto.encryptManifest(manifest, key: key)

        XCTAssertEqual(try VaultCrypto.decryptManifest(ciphertext, key: key), manifest)
        XCTAssertGreaterThanOrEqual(ciphertext.count, VaultCrypto.nonceSize + VaultCrypto.tagByteCount)
        XCTAssertNil(String(data: ciphertext, encoding: .utf8))
        let raw = String(decoding: ciphertext, as: UTF8.self)
        XCTAssertFalse(raw.contains("secret.txt"))
        XCTAssertFalse(raw.contains("Tài liệu"))
        XCTAssertFalse(raw.contains("\"nodes\""))
    }

    func testPassphraseOverloadUsesSalt() throws {
        let manifest = VaultManifest(
            updatedAt: 99,
            nodes: [VaultNode(id: "n", name: "a.txt", kind: VaultNode.kindFile, updatedAt: 99)]
        )
        let ciphertext = try VaultCrypto.encryptManifest(manifest, passphrase: passphrase, salt: salt)
        let decrypted = try VaultCrypto.decryptManifest(ciphertext, passphrase: passphrase, salt: salt)
        XCTAssertEqual(decrypted, manifest)

        XCTAssertThrowsError(
            try VaultCrypto.decryptManifest(ciphertext, passphrase: "wrong-passphrase", salt: salt)
        ) { error in
            XCTAssertEqual(error as? VaultCryptoError, .wrongPassphrase)
        }
    }

    func testTruncatedManifestFails() throws {
        let key = try VaultCrypto.deriveKey(passphrase: passphrase, salt: salt)
        XCTAssertThrowsError(try VaultCrypto.decrypt(Data([1, 2, 3]), key: key)) { error in
            XCTAssertEqual(error as? VaultCryptoError, .truncatedManifest)
        }
    }

    func testManifestDecodesDocumentedJSONWithNulls() throws {
        let json = """
        {
          "version": 1,
          "updatedAt": 1730000000000,
          "nodes": [
            {
              "id": "uuid",
              "parentId": null,
              "name": "string",
              "kind": "folder",
              "size": 123,
              "mime": null,
              "objectId": null,
              "storage": "sync",
              "encrypted": true,
              "createdAt": 0,
              "updatedAt": 0,
              "deletedAt": null
            }
          ]
        }
        """
        let manifest = try JSONDecoder().decode(VaultManifest.self, from: Data(json.utf8))
        XCTAssertEqual(manifest.version, 1)
        XCTAssertEqual(manifest.updatedAt, 1_730_000_000_000)
        XCTAssertEqual(manifest.nodes.count, 1)
        XCTAssertEqual(manifest.nodes[0].id, "uuid")
        XCTAssertNil(manifest.nodes[0].parentId)
        XCTAssertTrue(manifest.nodes[0].isFolder)
        XCTAssertFalse(manifest.nodes[0].isTombstone)

        let encoded = try JSONEncoder().encode(manifest.nodes[0])
        let object = try XCTUnwrap(
            JSONSerialization.jsonObject(with: encoded) as? [String: Any]
        )
        for key in [
            "id", "parentId", "name", "kind", "size", "mime", "objectId",
            "storage", "encrypted", "createdAt", "updatedAt", "deletedAt",
        ] {
            XCTAssertNotNil(object[key], "missing key \(key)")
        }
    }

    func testSaltIsRandomAndSized() {
        let first = VaultCrypto.generateSalt()
        let second = VaultCrypto.generateSalt()
        XCTAssertEqual(first.count, VaultCrypto.saltSize)
        XCTAssertEqual(second.count, VaultCrypto.saltSize)
        XCTAssertNotEqual(first, second)
    }

    func testPKCERFC7636Vector() {
        let verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        XCTAssertEqual(
            PKCE.challenge(for: verifier),
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        )
        let generated = PKCE.makeVerifier()
        XCTAssertEqual(generated.count, 64)
        XCTAssertTrue(generated.allSatisfy { PKCE.unreserved.contains($0) })
        XCTAssertNotEqual(PKCE.challenge(for: generated), generated)
    }
}
