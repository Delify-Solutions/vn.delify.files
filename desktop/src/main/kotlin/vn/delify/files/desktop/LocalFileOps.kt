package vn.delify.files.desktop

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Local zip / unzip built on java.util.zip. */
object LocalFileOps {
    /**
     * Zips [source] (file or folder) into a fresh archive next to it.
     * Folder archives contain the folder name as the root entry.
     */
    fun zip(source: File, onProgress: (String) -> Unit): File {
        val parent = source.parentFile ?: throw IOException("Không xác định được thư mục chứa tệp")
        val baseName = if (source.isDirectory) source.name else source.nameWithoutExtension.ifBlank { source.name }
        val archive = RemoteSupport.uniqueFile(parent, "$baseName.zip")
        val root = source.parentFile!!.toPath()
        var count = 0
        ZipOutputStream(FileOutputStream(archive)).use { output ->
            if (!source.isDirectory) {
                onProgress(source.name)
                FileInputStream(source).use { input ->
                    output.putNextEntry(ZipEntry(source.name))
                    input.copyTo(output)
                    output.closeEntry()
                }
                return archive
            }
            Files.walk(source.toPath()).use { stream ->
                stream.forEach { path ->
                    val file = path.toFile()
                    var relative = root.relativize(path).toString().replace(File.separatorChar, '/')
                    if (relative.isEmpty()) return@forEach
                    if (file.isDirectory) {
                        if (!relative.endsWith("/")) relative += "/"
                        output.putNextEntry(ZipEntry(relative))
                        output.closeEntry()
                    } else if (file.isFile) {
                        onProgress(file.name)
                        output.putNextEntry(ZipEntry(relative))
                        FileInputStream(file).use { input -> input.copyTo(output) }
                        output.closeEntry()
                        count++
                    }
                }
            }
        }
        if (!archive.isFile) throw IOException("Không tạo được tệp nén")
        return archive
    }

    /**
     * Extracts [archive] into a fresh folder next to it. Entry paths are validated so an
     * archive cannot write outside the destination (zip-slip).
     */
    fun unzip(archive: File, onProgress: (String) -> Unit): File {
        val parent = archive.parentFile ?: throw IOException("Không xác định được thư mục chứa tệp")
        val name = archive.nameWithoutExtension.ifBlank { archive.name }
        val destination = RemoteSupport.uniqueDir(parent, name)
        if (!destination.mkdirs() && !destination.isDirectory) {
            throw IOException("Không tạo được thư mục giải nén")
        }
        val root = destination.toPath().toAbsolutePath().normalize()
        val opened = try {
            ZipInputStream(FileInputStream(archive))
        } catch (t: Throwable) {
            destination.deleteRecursively()
            throw t
        }
        opened.use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val rawName = entry.name.replace('\\', '/')
                if (rawName.startsWith("/") || rawName.contains("..")) {
                    throw IOException("Tệp nén chứa đường dẫn không hợp lệ: ${entry.name}")
                }
                val target = root.resolve(rawName).normalize()
                if (!target.startsWith(root)) {
                    throw IOException("Tệp nén chứa đường dẫn không hợp lệ: ${entry.name}")
                }
                if (entry.isDirectory || rawName.endsWith("/")) {
                    target.toFile().mkdirs()
                } else {
                    target.parent?.toFile()?.mkdirs()
                    onProgress(rawName.substringAfterLast('/'))
                    target.toFile().outputStream().use { out -> input.copyTo(out) }
                }
            }
        }
        return destination
    }

    /** Offers an archive name suggestion without creating it. */
    fun zipNameFor(source: File): String =
        if (source.isDirectory) "${source.name}.zip" else "${source.nameWithoutExtension.ifBlank { source.name }}.zip"
}
