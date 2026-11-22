import XCTest
@testable import DelifyFiles

final class ProviderPresetsTests: XCTestCase {
    func testPresetCountMatchesAndroid() {
        // ProviderPresets.kt contains 24 templates: 15 S3, 8 WebDAV, 1 Telegram.
        XCTAssertEqual(ProviderPresets.all.count, 24)
        XCTAssertEqual(Set(ProviderPresets.all.map(\.id)).count, 24)
        XCTAssertEqual(ProviderPresets.all.filter { $0.type == .s3 }.count, 15)
        XCTAssertEqual(ProviderPresets.all.filter { $0.type == .webdav }.count, 8)
        XCTAssertEqual(ProviderPresets.all.filter { $0.type == .telegram }.count, 1)
    }

    func testCategoriesAndLogos() {
        XCTAssertEqual(ProviderPresets.categories.count, 3)
        for category in ProviderPresets.categories {
            XCTAssertFalse(ProviderPresets.all.filter { $0.category == category }.isEmpty)
        }
        // 23 brand logos come from the Android drawable resources. The generic
        // "WebDAV tùy chỉnh" preset intentionally falls back to a text tile.
        XCTAssertEqual(ProviderPresets.logoIds.count, 23)
        for preset in ProviderPresets.all where preset.id != "webdav_custom" {
            XCTAssertTrue(ProviderPresets.logoIds.contains(preset.id), "Missing logo for \(preset.id)")
        }
        XCTAssertFalse(ProviderPresets.logoIds.contains("webdav_custom"))
    }

    func testKnownPresetValues() throws {
        let r2 = try XCTUnwrap(ProviderPresets.byId("cloudflare_r2"))
        XCTAssertEqual(r2.endpoint, "https://<account_id>.r2.cloudflarestorage.com")
        XCTAssertEqual(r2.region, "auto")
        XCTAssertEqual(r2.colorArgb, 0xFFF6821F)

        let aws = try XCTUnwrap(ProviderPresets.byId("amazon_s3"))
        XCTAssertFalse(aws.pathStyle)
        XCTAssertEqual(aws.type, .s3)

        let nextcloud = try XCTUnwrap(ProviderPresets.byId("nextcloud"))
        XCTAssertEqual(nextcloud.type, .webdav)
        XCTAssertTrue(nextcloud.endpoint.contains("/remote.php/dav/files/"))

        XCTAssertNil(ProviderPresets.byId("not-a-provider"))
    }

    func testPresetCreatesEditableConnection() throws {
        let minio = try XCTUnwrap(ProviderPresets.byId("minio"))
        let connection = minio.makeConnection()
        XCTAssertEqual(connection.name, "MinIO")
        XCTAssertEqual(connection.type, .s3)
        XCTAssertEqual(connection.presetId, "minio")
        XCTAssertTrue(connection.pathStyle)
        XCTAssertFalse(connection.encryptUploads)
    }
}
