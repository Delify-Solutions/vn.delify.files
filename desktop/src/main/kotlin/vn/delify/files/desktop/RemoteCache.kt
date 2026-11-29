package vn.delify.files.desktop

import org.json.JSONArray
import org.json.JSONObject
import vn.delify.files.data.RemoteEntry
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class CachedPage(
    val entries: List<RemoteEntry>,
    val nextCursor: String?,
    val savedAt: Long,
    /** Cursor of the server-side metadata index, so the next pull only asks for deltas. */
    val serverCursor: Long = 0L,
)

/**
 * Local listing cache, keyed by connection and prefix.
 *
 * Paged backends (Telegram) can take seconds to answer, so the last known page is painted
 * immediately and refreshed in the background. The cache is a convenience only: a manual
 * refresh drops it, and a corrupt file is ignored instead of blocking the screen.
 */
object RemoteCache {
    private const val VERSION = 1
    private const val MAX_ENTRIES = 5_000

    /** Overridden by tests so a cache never touches the real profile. */
    internal var rootOverride: File? = null

    private val dir: File
        get() = (rootOverride ?: File(AppPaths.configDir, "cache")).apply { mkdirs() }

    fun load(connectionId: String, prefix: String): CachedPage? {
        val root = read(connectionId) ?: return null
        val page = root.optJSONObject("prefixes")?.optJSONObject(prefix) ?: return null
        val array = page.optJSONArray("entries") ?: return null
        val entries = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val key = item.optString("key")
            if (key.isBlank()) return@mapNotNull null
            RemoteEntry(
                key = key,
                name = item.optString("name"),
                isDir = item.optBoolean("isDir", false),
                size = item.optLong("size", 0L),
                lastModified = item.optLong("lastModified", 0L),
            )
        }
        return CachedPage(
            entries = entries,
            nextCursor = page.optString("nextCursor").takeIf { it.isNotBlank() },
            savedAt = page.optLong("savedAt", 0L),
            serverCursor = page.optLong("serverCursor", 0L),
        )
    }

    fun save(
        connectionId: String,
        prefix: String,
        entries: List<RemoteEntry>,
        nextCursor: String?,
        serverCursor: Long? = null,
    ) {
        if (entries.isEmpty()) return
        val root = read(connectionId) ?: JSONObject().put("version", VERSION).put("prefixes", JSONObject())
        val prefixes = root.optJSONObject("prefixes") ?: JSONObject()
        val array = JSONArray()
        entries.take(MAX_ENTRIES).forEach { entry ->
            array.put(
                JSONObject()
                    .put("key", entry.key)
                    .put("name", entry.name)
                    .put("isDir", entry.isDir)
                    .put("size", entry.size)
                    .put("lastModified", entry.lastModified),
            )
        }
        val previousCursor = prefixes.optJSONObject(prefix)?.optLong("serverCursor", 0L) ?: 0L
        prefixes.put(
            prefix,
            JSONObject()
                .put("entries", array)
                .put("nextCursor", nextCursor ?: "")
                .put("savedAt", System.currentTimeMillis())
                .put("serverCursor", serverCursor ?: previousCursor),
        )
        root.put("version", VERSION).put("prefixes", prefixes)
        write(connectionId, root)
    }

    fun clear(connectionId: String) {
        runCatching { fileFor(connectionId).delete() }
    }

    private fun read(connectionId: String): JSONObject? = runCatching {
        val file = fileFor(connectionId)
        if (!file.isFile) return null
        JSONObject(file.readText())
    }.getOrNull()

    private fun write(connectionId: String, root: JSONObject) {
        runCatching {
            val file = fileFor(connectionId)
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(root.toString())
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun fileFor(connectionId: String): File =
        File(dir, "remote-${connectionId.replace(Regex("[^A-Za-z0-9_-]"), "_")}.json")
}
