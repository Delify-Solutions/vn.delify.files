package vn.delify.files.data

enum class LibrarySource { DEVICE, S3, WEBDAV, TELEGRAM }

data class LibraryFolder(
    val id: String,
    val name: String,
    val parentId: String,
    val createdAt: Long,
)

data class LibraryItem(
    val id: String,
    val folderId: String,
    val name: String,
    val source: LibrarySource,
    val connectionId: String? = null,
    val remoteKey: String? = null,
    val localPath: String? = null,
    val size: Long = 0L,
    val lastModified: Long = 0L,
    val mime: String = "application/octet-stream",
    val encrypted: Boolean = false,
    val addedAt: Long = 0L,
)

fun ProviderType.asLibrarySource(): LibrarySource = when (this) {
    ProviderType.S3 -> LibrarySource.S3
    ProviderType.WEBDAV -> LibrarySource.WEBDAV
    ProviderType.TELEGRAM -> LibrarySource.TELEGRAM
}
