package vn.delify.files.tg

/**
 * Thin JNI bridge to TDLib's C JSON API (libtdjson).
 * All calls except create are safe from multiple threads.
 */
object TdNative {
    init {
        System.loadLibrary("tdjson")
        System.loadLibrary("tdjson_jni")
    }

    external fun create(): Long
    external fun send(client: Long, request: String)
    external fun receive(client: Long, timeout: Double): String?
    external fun execute(request: String): String?
}
