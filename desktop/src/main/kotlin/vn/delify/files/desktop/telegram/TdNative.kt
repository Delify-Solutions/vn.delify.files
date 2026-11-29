package vn.delify.files.desktop.telegram

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * JNA bridge to TDLib's C JSON API (`libtdjson`).
 *
 * TDLib is not on Maven Central, so the shared library ships inside the app; it is extracted
 * next to its OpenSSL dependencies on first use and loaded from that directory. `@loader_path`
 * rpaths mean the three files must stay together.
 */
internal interface TdJsonLibrary : Library {
    fun td_json_client_create(): Pointer?
    fun td_json_client_execute(client: Pointer?, request: String): Pointer?
    fun td_json_client_send(client: Pointer?, request: String)
    fun td_json_client_receive(client: Pointer?, timeout: Double): Pointer?
    fun td_json_client_destroy(client: Pointer?)
}

object TdNative {
    const val VERSION = "1.8.71"

    private val lock = Any()
    @Volatile
    private var library: TdJsonLibrary? = null

    fun create(): Pointer? = load().td_json_client_create()

    /** Executes a request that needs no client (getOption, setLogVerbosityLevel…). */
    fun execute(request: String): String? =
        load().td_json_client_execute(null, request)?.getString(0, Charsets.UTF_8.name())

    fun send(client: Pointer?, request: String) = load().td_json_client_send(client, request)

    fun receive(client: Pointer?, timeoutSeconds: Double): String? =
        load().td_json_client_receive(client, timeoutSeconds)?.getString(0, Charsets.UTF_8.name())

    fun destroy(client: Pointer?) = load().td_json_client_destroy(client)

    private fun load(): TdJsonLibrary = library ?: synchronized(lock) {
        library ?: loadLocked().also { library = it }
    }

    private fun loadLocked(): TdJsonLibrary {
        val dir = extract()
        return Native.load(File(dir, "libtdjson.dylib").absolutePath, TdJsonLibrary::class.java)
    }

    /**
     * Copies the bundled natives out of the jar once per version. macOS refuses to dlopen a
     * library from a jar, so a stable temp directory is used; files keep their ad-hoc signature.
     */
    private fun extract(): File {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val arch = System.getProperty("os.arch").orEmpty().lowercase()
        require(os.contains("mac")) { "Telegram trên desktop hiện hỗ trợ macOS." }
        require(arch == "aarch64" || arch == "arm64") { "Bản TDLib đóng gói là arm64 (Apple Silicon)." }

        val target = File(System.getProperty("java.io.tmpdir"), "defiles-tdlib-$VERSION")
        if (!target.isDirectory && !target.mkdirs()) error("Không tạo được thư mục TDLib: $target")
        for (name in NATIVE_FILES) {
            val dest = File(target, name)
            if (dest.isFile && dest.length() > 0L) continue
            val stream = TdNative::class.java.getResourceAsStream("/native/macos-arm64/$name")
                ?: error("Gói cài thiếu $name")
            stream.use { input -> Files.copy(input, dest.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            dest.setExecutable(true, false)
        }
        return target
    }

    private val NATIVE_FILES = listOf("libtdjson.dylib", "libssl.3.dylib", "libcrypto.3.dylib")
}
