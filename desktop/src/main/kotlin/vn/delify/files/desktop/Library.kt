package vn.delify.files.desktop

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The desktop app's own storage area.
 *
 * Users manage folders here, not the machine's file tree: everything shown in the Files
 * tab lives under [root]. Importing a file copies it in; exporting copies it back out.
 */
object Library {
    /** Per-OS application data directory, without depending on any third-party library. */
    fun dataDir(): File {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val home = File(System.getProperty("user.home"))
        val candidate = when {
            os.contains("mac") -> File(home, "Library/Application Support/DeFiles")
            os.contains("win") -> File(System.getenv("APPDATA") ?: File(home, "AppData/Roaming").path, "DeFiles")
            else -> File(System.getenv("XDG_DATA_HOME") ?: File(home, ".local/share").path, "DeFiles")
        }
        return candidate
    }

    /** The folder tree the Files tab browses. Created on first call. */
    fun root(): File {
        val dir = File(dataDir(), "Library")
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("Không tạo được thư viện: ${dir.absolutePath}")
        }
        return dir
    }

    /** Where "Xuất ra máy" writes unless the download folder is missing. */
    fun exportDir(): File {
        val home = File(System.getProperty("user.home"))
        return listOf(File(home, "Downloads"), home).firstOrNull { it.isDirectory } ?: home
    }

    /**
     * Copies [source] into [destination] without overwriting: `name.ext`, `name (2).ext`, …
     * Returns the file that was written.
     */
    fun copyInto(source: File, destination: File): File {
        if (!source.isFile) throw IOException("Chỉ nhập được tệp, không nhập thư mục")
        if (!destination.isDirectory && !destination.mkdirs()) {
            throw IOException("Không tạo được thư mục đích")
        }
        val target = RemoteSupport.uniqueFile(destination, source.name)
        Files.copy(source.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
        if (!target.isFile) throw IOException("Không sao chép được tệp")
        return target
    }

    /** True when [child] is inside [root] (guards navigation from escaping the library). */
    fun contains(root: File, child: File): Boolean {
        val rootPath = root.canonicalFile.toPath()
        val childPath = child.canonicalFile.toPath()
        return childPath.startsWith(rootPath)
    }
}
