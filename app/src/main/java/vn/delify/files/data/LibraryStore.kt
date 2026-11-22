package vn.delify.files.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Virtual, app-owned file library. Folders and items are independent of the system
 * filesystem; an item only references its actual storage backend (device app dir,
 * S3, WebDAV or Telegram).
 */
object LibraryStore {
    const val ROOT_ID = "root"

    private lateinit var prefs: SharedPreferences
    private lateinit var libraryDir: File
    private val lock = Any()

    private val _folders = MutableStateFlow<List<LibraryFolder>>(emptyList())
    val folders: StateFlow<List<LibraryFolder>> = _folders
    private val _items = MutableStateFlow<List<LibraryItem>>(emptyList())
    val items: StateFlow<List<LibraryItem>> = _items

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences("library", Context.MODE_PRIVATE)
        libraryDir = File(context.filesDir, "library").apply { mkdirs() }
        load()
    }

    fun dir(): File = libraryDir

    private fun load() {
        val raw = prefs.getString("data", null)
        val folders = ArrayList<LibraryFolder>()
        val items = ArrayList<LibraryItem>()
        if (raw != null) {
            runCatching {
                val root = JSONObject(raw)
                val fa = root.optJSONArray("folders") ?: JSONArray()
                for (i in 0 until fa.length()) {
                    val o = fa.getJSONObject(i)
                    folders.add(
                        LibraryFolder(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            parentId = o.optString("parentId"),
                            createdAt = o.optLong("createdAt"),
                        )
                    )
                }
                val ia = root.optJSONArray("items") ?: JSONArray()
                for (i in 0 until ia.length()) {
                    val o = ia.getJSONObject(i)
                    items.add(
                        LibraryItem(
                            id = o.optString("id"),
                            folderId = o.optString("folderId"),
                            name = o.optString("name"),
                            source = runCatching { LibrarySource.valueOf(o.optString("source")) }
                                .getOrDefault(LibrarySource.DEVICE),
                            connectionId = o.optString("connectionId").takeIf { it.isNotBlank() },
                            remoteKey = o.optString("remoteKey").takeIf { it.isNotBlank() },
                            localPath = o.optString("localPath").takeIf { it.isNotBlank() },
                            size = o.optLong("size"),
                            lastModified = o.optLong("lastModified"),
                            mime = o.optString("mime", "application/octet-stream"),
                            encrypted = o.optBoolean("encrypted"),
                            addedAt = o.optLong("addedAt"),
                        )
                    )
                }
            }
        }
        if (folders.none { it.id == ROOT_ID }) {
            folders.add(0, LibraryFolder(ROOT_ID, "Tệp", "", System.currentTimeMillis()))
        }
        _folders.value = folders
        _items.value = items
        persist()
    }

    private fun persist() {
        val root = JSONObject()
        val fa = JSONArray()
        _folders.value.forEach { f ->
            fa.put(JSONObject().apply {
                put("id", f.id)
                put("name", f.name)
                put("parentId", f.parentId)
                put("createdAt", f.createdAt)
            })
        }
        val ia = JSONArray()
        _items.value.forEach { it ->
            ia.put(JSONObject().apply {
                put("id", it.id)
                put("folderId", it.folderId)
                put("name", it.name)
                put("source", it.source.name)
                put("connectionId", it.connectionId ?: "")
                put("remoteKey", it.remoteKey ?: "")
                put("localPath", it.localPath ?: "")
                put("size", it.size)
                put("lastModified", it.lastModified)
                put("mime", it.mime)
                put("encrypted", it.encrypted)
                put("addedAt", it.addedAt)
            })
        }
        root.put("folders", fa)
        root.put("items", ia)
        prefs.edit().putString("data", root.toString()).apply()
    }

    fun folder(id: String): LibraryFolder? = _folders.value.firstOrNull { it.id == id }

    fun children(parentId: String): List<LibraryFolder> =
        _folders.value.filter { it.parentId == parentId && it.id != ROOT_ID }
            .sortedBy { it.name.lowercase() }

    fun itemsIn(folderId: String): List<LibraryItem> =
        _items.value.filter { it.folderId == folderId }
            .sortedBy { it.name.lowercase() }

    fun item(id: String): LibraryItem? = _items.value.firstOrNull { it.id == id }

    fun path(folderId: String): List<LibraryFolder> {
        val result = ArrayList<LibraryFolder>()
        var current = folder(folderId)
        var guard = 0
        while (current != null && current.id != ROOT_ID && guard++ < 64) {
            result.add(0, current)
            current = folder(current.parentId)
        }
        return result
    }

    fun flattenedFolders(): List<Pair<LibraryFolder, Int>> {
        val out = ArrayList<Pair<LibraryFolder, Int>>()
        val root = folder(ROOT_ID) ?: return out
        out.add(root to 0)
        fun walk(parent: String, depth: Int) {
            children(parent).forEach { child ->
                out.add(child to depth)
                walk(child.id, depth + 1)
            }
        }
        walk(ROOT_ID, 1)
        return out
    }

    fun createFolder(name: String, parentId: String): LibraryFolder {
        val folder = LibraryFolder(
            id = UUID.randomUUID().toString(),
            name = name,
            parentId = parentId,
            createdAt = System.currentTimeMillis(),
        )
        synchronized(lock) {
            _folders.value = _folders.value + folder
            persist()
        }
        return folder
    }

    fun renameFolder(id: String, name: String) {
        synchronized(lock) {
            _folders.value = _folders.value.map { if (it.id == id) it.copy(name = name) else it }
            persist()
        }
    }

    fun isDescendant(folderId: String, ancestorId: String): Boolean {
        var current = folder(folderId)
        var guard = 0
        while (current != null && guard++ < 64) {
            if (current.id == ancestorId) return true
            if (current.parentId.isBlank()) break
            current = folder(current.parentId)
        }
        return false
    }

    fun moveFolder(id: String, newParentId: String): Boolean {
        if (id == ROOT_ID) return false
        if (id == newParentId) return false
        if (isDescendant(newParentId, id)) return false
        synchronized(lock) {
            _folders.value = _folders.value.map {
                if (it.id == id) it.copy(parentId = newParentId) else it
            }
            persist()
        }
        return true
    }

    fun deleteFolderRecursive(id: String) {
        if (id == ROOT_ID) return
        val toDelete = HashSet<String>()
        toDelete.add(id)
        var changed = true
        while (changed) {
            changed = false
            _folders.value.forEach { f ->
                if (f.parentId in toDelete && f.id !in toDelete) {
                    toDelete.add(f.id)
                    changed = true
                }
            }
        }
        synchronized(lock) {
            val removedItems = _items.value.filter { it.folderId in toDelete }
            removedItems.forEach { deleteLocalFile(it) }
            _items.value = _items.value.filterNot { it.folderId in toDelete }
            _folders.value = _folders.value.filterNot { it.id in toDelete }
            persist()
        }
    }

    fun addItem(item: LibraryItem) {
        synchronized(lock) {
            _items.value = _items.value + item
            persist()
        }
    }

    /**
     * Inserts or updates a synced folder. Creation time is preserved for existing rows;
     * the id comes from the vault manifest so both devices agree on it.
     */
    fun upsertFolder(folder: LibraryFolder) {
        if (folder.id == ROOT_ID) return
        synchronized(lock) {
            val existing = _folders.value.firstOrNull { it.id == folder.id }
            _folders.value = if (existing == null) {
                _folders.value + folder
            } else {
                _folders.value.map {
                    if (it.id == folder.id) folder.copy(createdAt = it.createdAt) else it
                }
            }
            persist()
        }
    }

    /** Inserts or updates a synced item, preserving local-only fields like [localPath]. */
    fun upsertItem(item: LibraryItem) {
        synchronized(lock) {
            val existing = _items.value.firstOrNull { it.id == item.id }
            _items.value = if (existing == null) {
                _items.value + item
            } else {
                _items.value.map {
                    if (it.id == item.id) item.copy(addedAt = it.addedAt) else it
                }
            }
            persist()
        }
    }

    fun updateItem(item: LibraryItem) {
        synchronized(lock) {
            _items.value = _items.value.map { if (it.id == item.id) item else it }
            persist()
        }
    }

    fun moveItems(ids: Set<String>, destFolderId: String) {
        synchronized(lock) {
            _items.value = _items.value.map {
                if (it.id in ids) it.copy(folderId = destFolderId) else it
            }
            persist()
        }
    }

    fun removeItems(ids: Set<String>) {
        synchronized(lock) {
            val removed = _items.value.filter { it.id in ids }
            removed.forEach { deleteLocalFile(it) }
            _items.value = _items.value.filterNot { it.id in ids }
            persist()
        }
    }

    fun findRemoteItem(connectionId: String, remoteKey: String): LibraryItem? =
        _items.value.firstOrNull { it.connectionId == connectionId && it.remoteKey == remoteKey }

    fun searchItems(query: String): List<LibraryItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return _items.value.filter { it.name.lowercase().contains(q) }
            .sortedBy { it.name.lowercase() }
    }

    fun searchFolders(query: String): List<LibraryFolder> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return _folders.value.filter { it.id != ROOT_ID && it.name.lowercase().contains(q) }
            .sortedBy { it.name.lowercase() }
    }

    fun localFilesOf(folderId: String): List<LibraryItem> =
        _items.value.filter { it.folderId == folderId && it.localPath != null }

    private fun deleteLocalFile(item: LibraryItem) {
        val path = item.localPath ?: return
        runCatching {
            val file = File(path)
            if (file.canonicalPath.startsWith(libraryDir.canonicalPath + File.separator)) {
                file.delete()
            }
        }
    }
}
