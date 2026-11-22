package vn.delify.files.crypto

/** In-memory passphrase store; never persisted. */
object KeyVault {
    private val map = java.util.Collections.synchronizedMap(HashMap<String, String>())

    fun put(connectionId: String, passphrase: String) {
        map[connectionId] = passphrase
    }

    fun get(connectionId: String): String? = map[connectionId]

    fun clear(connectionId: String) {
        map.remove(connectionId)
    }
}
