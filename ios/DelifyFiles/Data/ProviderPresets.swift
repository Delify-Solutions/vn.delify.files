import Foundation

/// Port of `core/src/main/kotlin/vn/delify/files/data/ProviderPresets.kt`.
/// 23 templates grouped in the same three categories as the Android app.
enum ProviderPresets {
    static let categoryPopular = "Phổ biến"
    static let categoryObject = "Lưu trữ đối tượng"
    static let categoryWebDAV = "Tự lưu trữ / WebDAV"

    static let categories: [String] = [categoryPopular, categoryObject, categoryWebDAV]

    static let all: [StoragePreset] = [
        // Phổ biến
        StoragePreset(
            id: "telegram", title: "Telegram", type: .telegram,
            category: categoryPopular, iconText: "TG", colorArgb: 0xFF229ED9,
            hint: "Lưu trữ miễn phí qua Saved Messages"
        ),
        StoragePreset(
            id: "amazon_s3", title: "Amazon S3", type: .s3,
            category: categoryPopular, iconText: "S3", colorArgb: 0xFFFF9900,
            endpoint: "https://s3.us-east-1.amazonaws.com", region: "us-east-1",
            pathStyle: false, hint: "Bucket và khóa truy cập AWS"
        ),
        StoragePreset(
            id: "cloudflare_r2", title: "Cloudflare R2", type: .s3,
            category: categoryPopular, iconText: "R2", colorArgb: 0xFFF6821F,
            endpoint: "https://<account_id>.r2.cloudflarestorage.com", region: "auto",
            hint: "Thay <account_id> bằng ID tài khoản Cloudflare"
        ),
        StoragePreset(
            id: "backblaze_b2", title: "Backblaze B2", type: .s3,
            category: categoryPopular, iconText: "B2", colorArgb: 0xFFE21E29,
            endpoint: "https://s3.us-west-004.backblazeb2.com", region: "us-west-004",
            hint: "Endpoint theo region của bucket"
        ),

        // Lưu trữ đối tượng
        StoragePreset(
            id: "wasabi", title: "Wasabi", type: .s3,
            category: categoryObject, iconText: "W", colorArgb: 0xFF00CD3E,
            endpoint: "https://s3.us-east-1.wasabisys.com", region: "us-east-1",
            hint: "Chọn region đúng với bucket"
        ),
        StoragePreset(
            id: "digitalocean_spaces", title: "DigitalOcean Spaces", type: .s3,
            category: categoryObject, iconText: "DO", colorArgb: 0xFF0080FF,
            endpoint: "https://nyc3.digitaloceanspaces.com", region: "nyc3",
            hint: "Đổi nyc3 sang region của bạn"
        ),
        StoragePreset(
            id: "minio", title: "MinIO", type: .s3,
            category: categoryObject, iconText: "M", colorArgb: 0xFFC72E49,
            endpoint: "https://minio.example.com", region: "us-east-1",
            pathStyle: true, hint: "Máy chủ MinIO tự triển khai"
        ),
        StoragePreset(
            id: "storj", title: "Storj", type: .s3,
            category: categoryObject, iconText: "St", colorArgb: 0xFF2683FF,
            endpoint: "https://gateway.storjshare.io", region: "us-east-1",
            hint: "Dùng access key và secret key Storj"
        ),
        StoragePreset(
            id: "scaleway", title: "Scaleway", type: .s3,
            category: categoryObject, iconText: "Sc", colorArgb: 0xFF4F0599,
            endpoint: "https://s3.fr-par.scw.cloud", region: "fr-par",
            hint: "Region fr-par, nl-ams hoặc pl-waw"
        ),
        StoragePreset(
            id: "hetzner", title: "Hetzner", type: .s3,
            category: categoryObject, iconText: "H", colorArgb: 0xFFD50C2D,
            endpoint: "https://fsn1.your-objectstorage.com", region: "fsn1",
            hint: "Thay fsn1 bằng vị trí bucket"
        ),
        StoragePreset(
            id: "idrive_e2", title: "IDrive e2", type: .s3,
            category: categoryObject, iconText: "e2", colorArgb: 0xFF0B6BCB,
            endpoint: "https://us-west-2.idrivee2.com", region: "us-west-2",
            hint: "Endpoint theo region IDrive e2"
        ),
        StoragePreset(
            id: "filebase", title: "Filebase", type: .s3,
            category: categoryObject, iconText: "F", colorArgb: 0xFF5A4FF3,
            endpoint: "https://s3.filebase.com", region: "us-east-1",
            hint: "Bucket IPFS/S3 tương thích"
        ),
        StoragePreset(
            id: "oracle_object_storage", title: "Oracle", type: .s3,
            category: categoryObject, iconText: "O", colorArgb: 0xFFC74634,
            endpoint: "https://<namespace>.compat.objectstorage.us-ashburn-1.oraclecloud.com",
            region: "us-ashburn-1", hint: "Thay <namespace> bằng namespace tenancy"
        ),
        StoragePreset(
            id: "linode", title: "Linode", type: .s3,
            category: categoryObject, iconText: "L", colorArgb: 0xFF00A95C,
            endpoint: "https://us-east-1.linodeobjects.com", region: "us-east-1",
            hint: "Region us-east-1 hoặc theo bucket"
        ),
        StoragePreset(
            id: "dreamobjects", title: "DreamObjects", type: .s3,
            category: categoryObject, iconText: "D", colorArgb: 0xFF0E7490,
            endpoint: "https://objects-us-east-1.dream.io", region: "us-east-1",
            hint: "DreamHost object storage"
        ),
        StoragePreset(
            id: "s3_custom", title: "S3 tùy chỉnh", type: .s3,
            category: categoryObject, iconText: "S3", colorArgb: 0xFF8E7CC3,
            hint: "Tự nhập endpoint và thông tin xác thực"
        ),

        // Tự lưu trữ / WebDAV
        StoragePreset(
            id: "nextcloud", title: "Nextcloud", type: .webdav,
            category: categoryWebDAV, iconText: "NC", colorArgb: 0xFF0082C9,
            endpoint: "https://<host>/remote.php/dav/files/<user>",
            hint: "URL WebDAV đầy đủ tới thư mục"
        ),
        StoragePreset(
            id: "owncloud", title: "ownCloud", type: .webdav,
            category: categoryWebDAV, iconText: "oC", colorArgb: 0xFF1D2D50,
            endpoint: "https://<host>/remote.php/dav/files/<user>",
            hint: "URL WebDAV đầy đủ tới thư mục"
        ),
        StoragePreset(
            id: "seafile", title: "Seafile", type: .webdav,
            category: categoryWebDAV, iconText: "SF", colorArgb: 0xFFF7B32B,
            endpoint: "https://<host>/seafdav",
            hint: "Dùng mật khẩu WebDAV nếu có"
        ),
        StoragePreset(
            id: "synology", title: "Synology", type: .webdav,
            category: categoryWebDAV, iconText: "Sy", colorArgb: 0xFF6B7B8C,
            endpoint: "https://<host>:5006",
            hint: "Bật WebDAV Server trong DSM"
        ),
        StoragePreset(
            id: "qnap", title: "QNAP", type: .webdav,
            category: categoryWebDAV, iconText: "Q", colorArgb: 0xFF0F4FA8,
            endpoint: "https://<host>:8081",
            hint: "Bật WebDAV trong Control Panel"
        ),
        StoragePreset(
            id: "pcloud", title: "pCloud", type: .webdav,
            category: categoryWebDAV, iconText: "pC", colorArgb: 0xFF00C2FF,
            endpoint: "https://webdav.pcloud.com",
            hint: "Dùng email và mật khẩu pCloud"
        ),
        StoragePreset(
            id: "koofr", title: "Koofr", type: .webdav,
            category: categoryWebDAV, iconText: "K", colorArgb: 0xFF7CB342,
            endpoint: "https://app.koofr.net/dav/Koofr",
            hint: "Tạo mật khẩu ứng dụng trong Koofr"
        ),
        StoragePreset(
            id: "webdav_custom", title: "WebDAV tùy chỉnh", type: .webdav,
            category: categoryWebDAV, iconText: "DAV", colorArgb: 0xFF6D7A8A,
            endpoint: "https://<host>/dav",
            hint: "Tự nhập URL máy chủ WebDAV"
        ),
    ]

    private static let index: [String: StoragePreset] =
        Dictionary(uniqueKeysWithValues: all.map { ($0.id, $0) })

    static func byId(_ id: String) -> StoragePreset? { index[id] }

    /// Preset ids that ship a brand logo asset in this app.
    static let logoIds: Set<String> = [
        "telegram", "amazon_s3", "cloudflare_r2", "backblaze_b2", "wasabi",
        "digitalocean_spaces", "minio", "storj", "scaleway", "hetzner",
        "idrive_e2", "filebase", "oracle_object_storage", "linode",
        "dreamobjects", "s3_custom", "nextcloud", "owncloud", "seafile",
        "synology", "qnap", "pcloud", "koofr",
    ]
}
