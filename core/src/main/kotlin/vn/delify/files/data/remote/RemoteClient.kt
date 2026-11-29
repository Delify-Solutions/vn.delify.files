package vn.delify.files.data.remote

import vn.delify.files.data.Connection
import vn.delify.files.data.RemoteListing
import java.io.File

/** One page of a flat listing. [nextCursor] is opaque and null at the end. */
data class RemotePage(
    val entries: List<vn.delify.files.data.RemoteEntry>,
    val nextCursor: String? = null,
) {
    val hasMore: Boolean get() = nextCursor != null
}

interface RemoteClient {
    val connection: Connection

    /** Lists one level under [prefix] (folder-style, delimiter = '/'). Prefix '' means root. */
    fun list(prefix: String): RemoteListing

    /**
     * Lazily pages a flat listing. Backends that cannot page return null and callers fall
     * back to [list]. Telegram uses this: Saved Messages can hold far more than one screen.
     */
    fun listPage(prefix: String, cursor: String?, limit: Int): RemotePage? = null

    /** Size in bytes of the object. */
    fun head(key: String): Long

    /** Inclusive byte range read. */
    fun getRange(key: String, start: Long, endInclusive: Long): ByteArray

    /**
     * Uploads [file] to [key]. When [sha256Hex] is null the implementation may compute it.
     * [onProgress] receives bytes uploaded for this call.
     */
    fun put(file: File, key: String, sha256Hex: String?, onProgress: (Long) -> Unit)

    fun delete(key: String)

    fun mkdir(prefix: String)

    /** List + write probe + delete probe. Log lines are shown to the user. */
    fun test(log: (String) -> Unit): Boolean

    fun close()
}

class RemoteException(
    val status: Int,
    val code: String?,
    message: String,
) : java.io.IOException(message) {
    override fun toString(): String = buildString {
        append(message)
        if (status > 0) append(" (HTTP $status)")
        if (!code.isNullOrBlank()) append(" [$code]")
    }
}
