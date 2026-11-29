package vn.delify.files.desktop.telegram

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.W32APIOptions
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * JNA bridge to TDLib's C JSON API (`tdjson`).
 *
 * TDLib is not on Maven Central, so the shared library ships inside the app together with
 * the DLLs/dylibs it depends on (OpenSSL, zlib). The files are extracted together on first
 * use; macOS resolves them through `@loader_path` rpaths, Windows through `SetDllDirectoryW`.
 */
internal interface TdJsonLibrary : Library {
    fun td_json_client_create(): Pointer?
    fun td_json_client_execute(client: Pointer?, request: String): Pointer?
    fun td_json_client_send(client: Pointer?, request: String)
    fun td_json_client_receive(client: Pointer?, timeout: Double): Pointer?
    fun td_json_client_destroy(client: Pointer?)
}

internal interface WinKernel32 : Library {
    fun SetDllDirectoryW(path: String): Boolean
}

object TdNative {
    const val VERSION = "1.8.71"

    private val osName = System.getProperty("os.name").orEmpty().lowercase()
    private val osArch = System.getProperty("os.arch").orEmpty().lowercase()
    private val isMac = osName.contains("mac")
    private val isWindows = osName.contains("win")

    /** True when natives for this OS/arch are packaged. */
    val isSupportedPlatform: Boolean = when {
        isMac -> osArch == "aarch64" || osArch == "arm64"
        isWindows -> osArch.contains("64") || osArch == "amd64" || osArch == "x86_64"
        else -> false
    }

    private val platformDir: String = if (isMac) "macos-arm64" else "windows-x64"
    private val primaryLibrary: String = if (isMac) "libtdjson.dylib" else "tdjson.dll"
    private val nativeFiles: List<String> = if (isMac) {
        listOf("libtdjson.dylib", "libssl.3.dylib", "libcrypto.3.dylib")
    } else {
        listOf("tdjson.dll", "libcrypto-3-x64.dll", "libssl-3-x64.dll", "libz.dll")
    }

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
        check(isSupportedPlatform) {
            "Telegram desktop hiện hỗ trợ macOS Apple Silicon và Windows x64 (máy này: $osName/$osArch)."
        }
        val dir = extract()
        if (isWindows) {
            // Dependent DLLs are resolved from the library's directory, not the app's.
            runCatching {
                Native.load("kernel32", WinKernel32::class.java, W32APIOptions.DEFAULT_OPTIONS)
                    .SetDllDirectoryW(dir.absolutePath)
            }
        }
        return Native.load(File(dir, primaryLibrary).absolutePath, TdJsonLibrary::class.java)
    }

    /**
     * Copies the bundled natives out of the jar once per version. Neither macOS nor Windows
     * loads shared libraries from inside a jar, so a stable temp directory is used; files keep
     * their ad-hoc signature.
     */
    private fun extract(): File {
        val target = File(System.getProperty("java.io.tmpdir"), "defiles-tdlib-$VERSION/$platformDir")
        if (!target.isDirectory && !target.mkdirs()) error("Không tạo được thư mục TDLib: $target")
        for (name in nativeFiles) {
            val dest = File(target, name)
            if (dest.isFile && dest.length() > 0L) continue
            val stream = TdNative::class.java.getResourceAsStream("/native/$platformDir/$name")
                ?: error("Gói cài thiếu $name cho $platformDir")
            stream.use { input -> Files.copy(input, dest.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            dest.setExecutable(true, false)
        }
        return target
    }
}
