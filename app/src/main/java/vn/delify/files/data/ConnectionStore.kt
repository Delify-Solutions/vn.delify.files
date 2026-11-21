package vn.delify.files.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

object ConnectionStore {
    private lateinit var prefs: SharedPreferences
    private val _connections = MutableStateFlow<List<Connection>>(emptyList())
    val connections: StateFlow<List<Connection>> = _connections

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences("connections", Context.MODE_PRIVATE)
        reload()
    }

    private fun reload() {
        val raw = prefs.getString("items", "[]") ?: "[]"
        _connections.value = runCatching { decode(raw) }.getOrDefault(emptyList())
    }

    fun get(id: String): Connection? = _connections.value.firstOrNull { it.id == id }

    fun save(connection: Connection) {
        val id = connection.id.ifBlank { UUID.randomUUID().toString() }
        val updated = _connections.value.toMutableList()
        val idx = updated.indexOfFirst { it.id == id }
        val value = connection.copy(id = id)
        if (idx >= 0) updated[idx] = value else updated.add(value)
        persist(updated)
    }

    fun delete(id: String) {
        persist(_connections.value.filterNot { it.id == id })
    }

    private fun persist(items: List<Connection>) {
        _connections.value = items
        prefs.edit().putString("items", encode(items)).apply()
    }

    private fun encode(items: List<Connection>): String {
        val arr = JSONArray()
        items.forEach { c ->
            arr.put(JSONObject().apply {
                put("id", c.id)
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
            })
        }
        return arr.toString()
    }

    private fun decode(raw: String): List<Connection> {
        val arr = JSONArray(raw)
        val result = ArrayList<Connection>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            result.add(
                Connection(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    type = runCatching { ProviderType.valueOf(o.optString("type")) }.getOrDefault(ProviderType.S3),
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
            )
        }
        return result
    }
}
