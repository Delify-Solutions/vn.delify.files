package vn.delify.files.data.remote

import vn.delify.files.data.Connection
import vn.delify.files.data.RemoteListing
import java.io.File

interface RemoteClient {
    val connection: Connection

    /** Lists one level under [prefix] (folder-style, delimiter = '/'). Prefix '' means root. */
    fun list(prefix: String): RemoteListing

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
