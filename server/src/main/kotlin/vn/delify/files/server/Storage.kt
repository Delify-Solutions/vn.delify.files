package vn.delify.files.server

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Content-addressed encrypted blob storage: `objects/<aa>/<sha256>`. */
class ObjectStore(
    private val root: Path,
    private val tmpDir: Path,
) {
    init {
        Files.createDirectories(root)
        Files.createDirectories(tmpDir)
        Files.list(tmpDir).use { entries ->
            entries.forEach { path ->
                runCatching { Files.deleteIfExists(path) }
            }
        }
    }

    fun pathFor(objectId: String): Path =
        root.resolve(objectId.substring(0, 2)).resolve(objectId)

    fun newTempFile(): Path = Files.createTempFile(tmpDir, "upload-", ".part")

    /**
     * Moves [temp] into place unless the content-addressed target already exists.
     * Returns true when this call installed a new blob.
     */
    fun install(temp: Path, objectId: String): Boolean {
        val target = pathFor(objectId)
        Files.createDirectories(target.parent)
        if (Files.exists(target)) {
            Files.deleteIfExists(temp)
            return false
        }
        return try {
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp, target)
            }
            true
        } catch (e: FileAlreadyExistsException) {
            Files.deleteIfExists(temp)
            false
        }
    }

    fun deleteIfExists(objectId: String) {
        runCatching {
            Files.deleteIfExists(pathFor(objectId))
        }
    }

}
