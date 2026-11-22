package vn.delify.files.data

enum class ProviderType { S3, WEBDAV, TELEGRAM }

data class Connection(
    val id: String,
    val name: String,
    val type: ProviderType,
    val endpoint: String = "",
    val bucket: String = "",
    val accessKey: String = "",
    val secretKey: String = "",
    val sessionToken: String = "",
    val region: String = "",
    val basePath: String = "",
    val pathStyle: Boolean = true,
    val encryptUploads: Boolean = false,
)

data class RemoteEntry(
    val key: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val lastModified: Long,
)

data class RemoteListing(
    val entries: List<RemoteEntry>,
    val truncated: Boolean = false,
)
