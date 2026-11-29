package vn.delify.files.desktop

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import vn.delify.files.data.RemoteEntry
import vn.delify.files.desktop.account.AccountStore
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Client for the server-side metadata index (`/remote-index`).
 *
 * Only listing metadata travels: key, name, size, message id and an optional sha256. File
 * contents never leave the storage provider. Every call is best-effort: without an account
 * token the index is simply unused.
 */
object RemoteIndexClient {
    data class IndexEntry(
        val key: String,
        val name: String,
        val isDir: Boolean,
        val size: Long,
        val messageId: Long?,
        val sha256: String?,
        val deleted: Boolean = false,
    )

    data class Pull(val entries: List<IndexEntry>, val cursor: Long)

    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    fun isAvailable(): Boolean = !AccountStore().loadSession().token.isNullOrBlank()

    fun pull(connectionId: String, prefix: String, since: Long): Pull? {
        val session = AccountStore().loadSession()
        val token = session.token ?: return null
        val url = buildString {
            append(session.baseUrl.trimEnd('/'))
            append("/remote-index/")
            append(URLEncoder.encode(connectionId, Charsets.UTF_8))
            append("?prefix=")
            append(URLEncoder.encode(prefix, Charsets.UTF_8))
            append("&since=")
            append(since.coerceAtLeast(0))
        }
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = JSONObject(response.body?.string().orEmpty())
            val array = body.optJSONArray("entries") ?: JSONArray()
            val entries = (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val key = item.optString("key")
                if (key.isBlank()) return@mapNotNull null
                IndexEntry(
                    key = key,
                    name = item.optString("name"),
                    isDir = item.optBoolean("isDir", false),
                    size = item.optLong("size", 0L),
                    messageId = item.optLong("messageId", 0L).takeIf { it > 0 },
                    sha256 = item.optString("sha256").takeIf { it.isNotBlank() },
                    deleted = item.optBoolean("deleted", false),
                )
            }
            return Pull(entries, body.optLong("cursor", since))
        }
    }

    /** Returns the server timestamp of the write, usable as the next `since`. */
    fun push(
        connectionId: String,
        prefix: String,
        entries: List<IndexEntry>,
        deleted: List<String>,
    ): Long? {
        val session = AccountStore().loadSession()
        val token = session.token ?: return null
        if (entries.isEmpty() && deleted.isEmpty()) return null
        val payload = JSONObject()
            .put("prefix", prefix)
            .put(
                "entries",
                JSONArray().apply {
                    entries.forEach { entry ->
                        put(
                            JSONObject()
                                .put("key", entry.key)
                                .put("name", entry.name)
                                .put("isDir", entry.isDir)
                                .put("size", entry.size)
                                .apply {
                                    entry.messageId?.let { put("messageId", it) }
                                    entry.sha256?.let { put("sha256", it) }
                                },
                        )
                    }
                },
            )
            .put("deleted", JSONArray().apply { deleted.forEach { put(it) } })
        val request = Request.Builder()
            .url("${session.baseUrl.trimEnd('/')}/remote-index/${URLEncoder.encode(connectionId, Charsets.UTF_8)}")
            .header("Authorization", "Bearer $token")
            .put(payload.toString().toRequestBody(jsonMedia))
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            return runCatching { JSONObject(response.body?.string().orEmpty()).optLong("updatedAt", 0L) }
                .getOrNull()
                ?.takeIf { it > 0 }
        }
    }

    fun messageIdOf(key: String): Long? =
        key.split('/').getOrNull(1)?.toLongOrNull()

    fun toIndexEntry(entry: RemoteEntry): IndexEntry = IndexEntry(
        key = entry.key,
        name = entry.name,
        isDir = entry.isDir,
        size = entry.size,
        messageId = messageIdOf(entry.key),
        sha256 = null,
    )

    fun toRemoteEntry(entry: IndexEntry): RemoteEntry = RemoteEntry(
        key = entry.key,
        name = entry.name,
        isDir = entry.isDir,
        size = entry.size,
        lastModified = 0L,
    )
}
