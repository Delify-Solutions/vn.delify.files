package vn.delify.files.desktop.account

import vn.delify.files.crypto.EncFile
import vn.delify.files.sync.SyncApiClient
import vn.delify.files.sync.SyncEngine
import vn.delify.files.sync.SyncHttpException
import vn.delify.files.sync.VaultCrypto
import vn.delify.files.sync.VaultManifest
import vn.delify.files.sync.VaultNode
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import javax.crypto.SecretKey

/** Human-readable progress for the sync panel and the status bar. */
data class SyncProgress(
    val phase: String,
    val done: Long = 0,
    val total: Long = -1,
)

data class VaultSyncOutcome(
    val revision: Long,
    val salt: String,
    val manifest: VaultManifest,
    val refs: Map<String, LocalObjectRef>,
    val remoteOnly: Set<String>,
    val quotaBytes: Long,
    val usedBytes: Long,
    val uploaded: Int,
    val downloaded: Int,
    val changed: Boolean,
    val message: String,
)

/**
 * One encrypted vault synchronization:
 *
 * 1. Validate the passphrase against the remote manifest before uploading.
 * 2. Map the local folder to a manifest, encrypt changed files, upload objects.
 * 3. Pull + merge + push through [SyncEngine] (conflict retries included).
 * 4. Apply tombstones, download and decrypt missing objects.
 */
class VaultSyncService(
    private val client: SyncApiClient,
    private val vaultDir: File,
    private val passphrase: String,
    private val key: SecretKey,
    private val saltHint: String,
    private val cache: CachedVault?,
    private val preserveMissing: Boolean = false,
    private val onProgress: (SyncProgress) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun sync(): VaultSyncOutcome {
        onProgress(SyncProgress("Đang kiểm tra tài khoản…"))
        val stateBefore = client.state()
        val salt = stateBefore.vaultSalt?.takeIf { it.isNotBlank() }
            ?: cache?.salt?.takeIf { it.isNotBlank() }
            ?: saltHint

        // A wrong passphrase must fail before any ciphertext is uploaded.
        val remoteBytes = client.getManifest()
        if (remoteBytes.isNotEmpty()) {
            VaultCrypto.decryptManifest(remoteBytes, key)
        }

        val scan = VaultMapping.scan(
            root = vaultDir,
            previous = cache?.manifest,
            refs = cache?.refs.orEmpty(),
            preserveMissing = preserveMissing,
            now = now(),
        )
        val currentCache = cache
        if (
            !preserveMissing &&
            currentCache != null &&
            scan.uploads.isEmpty() &&
            stateBefore.revision == currentCache.revision &&
            VaultMapping.manifestsEqual(scan.manifest, currentCache.manifest)
        ) {
            onProgress(SyncProgress("Không có thay đổi cần đồng bộ."))
            return VaultSyncOutcome(
                revision = currentCache.revision,
                salt = salt,
                manifest = currentCache.manifest,
                refs = currentCache.refs,
                remoteOnly = currentCache.remoteOnly,
                quotaBytes = stateBefore.quotaBytes,
                usedBytes = stateBefore.usedBytes,
                uploaded = 0,
                downloaded = 0,
                changed = false,
                message = "Không có thay đổi cần đồng bộ.",
            )
        }

        val refs = scan.refs.toMutableMap()
        val objectIds = HashMap<String, String>()
        var uploaded = 0
        scan.uploads.forEachIndexed { index, upload ->
            val label = "${index + 1}/${scan.uploads.size}"
            onProgress(
                SyncProgress("Mã hoá ${upload.file.name} ($label)", 0, upload.size),
            )
            val temp = Files.createTempFile("delify-sync-", ".enc").toFile()
            try {
                val encrypted = EncFile.encryptFile(upload.file, passphrase, temp) { done ->
                    onProgress(SyncProgress("Mã hoá ${upload.file.name} ($label)", done, upload.size))
                }
                onProgress(
                    SyncProgress("Tải lên ${upload.file.name} ($label)", index.toLong(), scan.uploads.size.toLong()),
                )
                val objectId = try {
                    client.putObject(encrypted.file.readBytes())
                } catch (e: SyncHttpException) {
                    if (e.status == 409) encrypted.sha256Hex else throw e
                }
                objectIds[upload.nodeId] = objectId
                refs[upload.nodeId] = LocalObjectRef(objectId, upload.size, upload.mtime)
                uploaded++
            } finally {
                temp.delete()
            }
        }

        val localManifest = VaultMapping.applyObjectIds(scan, objectIds, now())
        onProgress(SyncProgress("Đang hợp nhất danh mục…"))
        val result = SyncEngine(client, VaultCrypto, passphrase).sync(localManifest)
        val merged = result.manifest
        val paths = VaultMapping.relativePaths(merged)

        applyTombstones(merged, paths, refs)

        val folders = merged.nodes.filter {
            it.deletedAt == null && it.kind == VaultNode.KIND_FOLDER && it.storage == VaultMapping.STORAGE_SYNC
        }.sortedBy { paths[it.id]?.count { char -> char == '/' } ?: 0 }
        for (node in folders) {
            val relative = paths[node.id] ?: continue
            val target = VaultMapping.resolve(vaultDir, relative) ?: continue
            if (target.isFile) target.delete()
            target.mkdirs()
        }

        val files = merged.nodes.filter {
            it.deletedAt == null &&
                it.kind == VaultNode.KIND_FILE &&
                it.storage == VaultMapping.STORAGE_SYNC &&
                it.objectId != null
        }.sortedBy { paths[it.id].orEmpty() }

        var downloaded = 0
        files.forEachIndexed { index, node ->
            val objectId = node.objectId ?: return@forEachIndexed
            val relative = paths[node.id] ?: return@forEachIndexed
            val destination = VaultMapping.resolve(vaultDir, relative) ?: return@forEachIndexed
            val ref = refs[node.id]
            val upToDate = destination.isFile &&
                ref != null &&
                ref.objectId == objectId &&
                ref.size == destination.length() &&
                ref.mtime == destination.lastModified() &&
                destination.length() == node.size
            if (upToDate) return@forEachIndexed

            onProgress(
                SyncProgress(
                    "Đang tải ${node.name} (${index + 1}/${files.size})",
                    index.toLong(),
                    files.size.toLong(),
                ),
            )
            val bytes = client.getObject(objectId)
            decryptToFile(bytes, destination)
            refs[node.id] = LocalObjectRef(objectId, destination.length(), destination.lastModified())
            downloaded++
        }

        val liveIds = merged.nodes.filter { it.deletedAt == null }.mapTo(HashSet()) { it.id }
        val liveRefs = refs.filterKeys { it in liveIds }
        val finalState = runCatching { client.state() }.getOrNull()
        val finalSalt = finalState?.vaultSalt?.takeIf { it.isNotBlank() } ?: salt
        val message = when {
            uploaded > 0 && downloaded > 0 -> "Đồng bộ hoàn tất: tải lên $uploaded, nhận $downloaded tệp."
            uploaded > 0 -> "Đã tải lên $uploaded tệp."
            downloaded > 0 -> "Đã nhận $downloaded tệp từ máy chủ."
            else -> "Đã cập nhật danh mục kho."
        }
        onProgress(SyncProgress(message))
        return VaultSyncOutcome(
            revision = result.revision,
            salt = finalSalt,
            manifest = merged,
            refs = liveRefs,
            remoteOnly = scan.remoteOnly,
            quotaBytes = finalState?.quotaBytes ?: stateBefore.quotaBytes,
            usedBytes = finalState?.usedBytes ?: stateBefore.usedBytes,
            uploaded = uploaded,
            downloaded = downloaded,
            changed = true,
            message = message,
        )
    }

    private fun applyTombstones(
        manifest: VaultManifest,
        paths: Map<String, String>,
        refs: MutableMap<String, LocalObjectRef>,
    ) {
        val tombstones = manifest.nodes
            .filter { it.deletedAt != null && it.storage == VaultMapping.STORAGE_SYNC }
            .sortedByDescending { paths[it.id]?.count { char -> char == '/' } ?: 0 }
        for (node in tombstones) {
            val relative = paths[node.id] ?: continue
            val target = VaultMapping.resolve(vaultDir, relative) ?: continue
            if (target.exists()) {
                if (target.isDirectory) target.deleteRecursively() else target.delete()
            }
            refs.remove(node.id)
        }
    }

    private fun decryptToFile(ciphertext: ByteArray, destination: File) {
        try {
            val header = EncFile.parseHeader(ciphertext, ciphertext.size.toLong())
            val secret = EncFile.deriveKey(passphrase, header.salt)
            val parent = destination.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
                throw IOException("Không tạo được thư mục ${parent.absolutePath}")
            }
            val temp = File(
                parent,
                "${destination.name}.part-${System.nanoTime()}",
            )
            try {
                temp.outputStream().buffered().use { output ->
                    for (index in 0 until header.chunkCount()) {
                        val start = header.chunkCipherStart(index).toInt()
                        val length = header.chunkCipherLength(index).toInt()
                        val chunk = ciphertext.copyOfRange(start, start + length)
                        output.write(EncFile.decryptChunk(chunk, index, secret, header))
                    }
                }
                if (destination.isDirectory) destination.deleteRecursively()
                Files.move(
                    temp.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                temp.delete()
            }
        } catch (e: GeneralSecurityException) {
            throw IOException("Không giải mã được tệp đồng bộ (sai mã khoá hoặc tệp hỏng).", e)
        }
    }
}
