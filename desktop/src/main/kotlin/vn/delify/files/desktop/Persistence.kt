package vn.delify.files.desktop

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import vn.delify.files.data.Connection
import vn.delify.files.data.ProviderType
import vn.delify.files.data.StoragePresets
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

/** A persisted connection plus the provider template it was created from (used for branding). */
data class StoredConnection(
    val connection: Connection,
    val presetId: String = "",
)

object AppPaths {
    private val osName: String = System.getProperty("os.name").orEmpty().lowercase()

    /** Platform configuration directory, e.g. ~/Library/Application Support/DeFiles. */
    val configDir: File by lazy {
        val dir = resolveConfigDir("DeFiles", "defiles")
        if (!dir.exists()) {
            // Keep account/connection state from the 0.3.x "Delify Files" builds.
            val legacy = resolveConfigDir("Delify Files", "delify-files")
            if (legacy.exists()) {
                runCatching { legacy.copyRecursively(dir, overwrite = false) }
            }
        }
        dir
    }

    private fun resolveConfigDir(dirName: String, linuxName: String): File = when {
        osName.contains("mac") -> File(
            System.getProperty("user.home"),
            "Library/Application Support/$dirName",
        )
        osName.contains("win") -> {
            val base = System.getenv("APPDATA")
                ?: File(System.getProperty("user.home"), "AppData/Roaming").absolutePath
            File(base, dirName)
        }
        else -> {
            val base = System.getenv("XDG_CONFIG_HOME")
                ?.takeIf { it.isNotBlank() }
                ?: File(System.getProperty("user.home"), ".config").absolutePath
            File(base, linuxName)
        }
    }

    val connectionsFile: File get() = File(configDir, "connections.json")
}

/** JSON codec kept separate so it can be exercised by tests without touching the real config dir. */
object ConnectionsJson {
    fun encode(items: List<StoredConnection>): String {
        val array = JSONArray()
        items.forEach { stored ->
            val c = stored.connection
            array.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("presetId", stored.presetId.ifBlank { inferPresetId(c) })
                    put("name", c.name)
                    put("type", c.type.name)
                    put("endpoint", c.endpoint)
                    put("bucket", c.bucket)
                    put("accessKey", c.accessKey)
                    put("secretKey", c.secretKey)
                    put("sessionToken", c.sessionToken)
                    put("region", c.region)
                    put("basePath", c.basePath)
                    put("pathStyle", c.pathStyle)
                    put("encryptUploads", c.encryptUploads)
                },
            )
        }
        return JSONObject().apply {
            put("version", 1)
            put("connections", array)
        }.toString(2)
    }

    fun decode(raw: String): List<StoredConnection> {
        if (raw.isBlank()) return emptyList()
        val root = JSONObject(raw)
        val array = root.optJSONArray("connections") ?: JSONArray()
        val result = ArrayList<StoredConnection>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val type = runCatching { ProviderType.valueOf(o.optString("type")) }
                .getOrDefault(ProviderType.S3)
            val connection = Connection(
                id = o.optString("id"),
                name = o.optString("name"),
                type = type,
                endpoint = o.optString("endpoint"),
                bucket = o.optString("bucket"),
                accessKey = o.optString("accessKey"),
                secretKey = o.optString("secretKey"),
                sessionToken = o.optString("sessionToken"),
                region = o.optString("region"),
                basePath = o.optString("basePath"),
                pathStyle = o.optBoolean("pathStyle", true),
                encryptUploads = o.optBoolean("encryptUploads", false),
            )
            val presetId = o.optString("presetId").ifBlank { inferPresetId(connection) }
            result.add(StoredConnection(connection, presetId))
        }
        return result
    }

    fun inferPresetId(connection: Connection): String {
        val endpoint = connection.endpoint.trimEnd('/')
        StoragePresets.all.firstOrNull { preset ->
            preset.type == connection.type &&
                preset.endpoint.isNotBlank() &&
                preset.endpoint.trimEnd('/').equals(endpoint, ignoreCase = true)
        }?.let { return it.id }
        return if (connection.type == ProviderType.WEBDAV) "webdav_custom" else "s3_custom"
    }
}

/**
 * Loads and saves the connection list. Writes are atomic and the file gets 0600 permissions
 * on POSIX systems because it contains credentials.
 */
class ConnectionsRepository(
    private val file: File = AppPaths.connectionsFile,
) {
    private val _items = MutableStateFlow(load(file))
    val items: StateFlow<List<StoredConnection>> = _items.asStateFlow()

    fun get(id: String): StoredConnection? = _items.value.firstOrNull { it.connection.id == id }

    /** Returns an error message, or null on success. */
    @Synchronized
    fun save(stored: StoredConnection): String? {
        val updated = _items.value.toMutableList()
        val index = updated.indexOfFirst { it.connection.id == stored.connection.id }
        if (index >= 0) updated[index] = stored else updated.add(stored)
        return commit(updated)
    }

    /** Returns an error message, or null on success. */
    @Synchronized
    fun delete(id: String): String? {
        val updated = _items.value.filterNot { it.connection.id == id }
        return commit(updated)
    }

    private fun commit(updated: List<StoredConnection>): String? = try {
        writeAtomically(file, ConnectionsJson.encode(updated))
        _items.value = updated
        null
    } catch (t: Throwable) {
        t.message ?: t.javaClass.simpleName
    }

    private fun load(file: File): List<StoredConnection> {
        if (!file.isFile) return emptyList()
        return try {
            ConnectionsJson.decode(file.readText(Charsets.UTF_8))
        } catch (t: Throwable) {
            System.err.println("DeFiles: cannot read ${file.name}: ${t.message}")
            emptyList()
        }
    }

    private fun writeAtomically(target: File, content: String) {
        val dir = target.parentFile ?: throw IOException("Không xác định được thư mục cấu hình")
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("Không tạo được thư mục ${dir.absolutePath}")
        }
        val temp = File.createTempFile("connections", ".json.tmp", dir)
        try {
            temp.writeText(content, Charsets.UTF_8)
            try {
                Files.setPosixFilePermissions(
                    temp.toPath(),
                    setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                )
            } catch (_: UnsupportedOperationException) {
                // Windows: ACLs are inherited from the user profile directory.
            }
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
