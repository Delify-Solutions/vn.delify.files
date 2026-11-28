package vn.delify.files.desktop.account

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.awt.Desktop
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Result delivered by the loopback OAuth redirect. */
sealed interface OAuthCallbackResult {
    data class Code(val code: String) : OAuthCallbackResult
    data class Failure(val message: String) : OAuthCallbackResult
}

/**
 * Parses the OAuth redirect query string. The `state` parameter is validated before the
 * authorization code is trusted or a provider error is surfaced.
 */
object OAuthCallback {
    fun parse(parameters: Map<String, String>, expectedState: String): OAuthCallbackResult {
        val state = parameters["state"].orEmpty()
        if (expectedState.isBlank() || state != expectedState) {
            return OAuthCallbackResult.Failure(
                "Phản hồi đăng nhập không hợp lệ (state không khớp). Vui lòng thử lại.",
            )
        }
        val error = parameters["error"].orEmpty()
        if (error.isNotBlank()) {
            val description = parameters["error_description"].orEmpty()
            val detail = description.ifBlank { error }
            return OAuthCallbackResult.Failure("Nhà cung cấp từ chối đăng nhập: $detail")
        }
        val code = parameters["code"].orEmpty()
        if (code.isBlank()) {
            return OAuthCallbackResult.Failure("Không nhận được mã uỷ quyền từ nhà cung cấp.")
        }
        return OAuthCallbackResult.Code(code)
    }

    /** Decodes `a=1&b=two+words`; later duplicates win. */
    fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isEmpty()) return@forEach
            val index = pair.indexOf('=')
            val rawKey = if (index >= 0) pair.substring(0, index) else pair
            val rawValue = if (index >= 0) pair.substring(index + 1) else ""
            val key = decode(rawKey)
            if (key.isNotBlank()) result[key] = decode(rawValue)
        }
        return result
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8) }.getOrDefault(value)
}

/**
 * One-shot loopback HTTP server used as the OAuth redirect target.
 *
 * The server binds `127.0.0.1` on an ephemeral port, captures `/auth/callback`, validates
 * `state`, then completes [await]. It must be closed in a `finally` block.
 */
class LoopbackOAuthServer(
    expectedState: String,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) : AutoCloseable {
    /** The relay assigns its own `state`, so this may change after the server starts. */
    @Volatile
    var expectedState: String = expectedState
    private val result = CompletableDeferred<OAuthCallbackResult>()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "delify-oauth-loopback").apply { isDaemon = true }
    }
    private val server: HttpServer = HttpServer.create(
        InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0),
        0,
    )

    val port: Int get() = server.address.port
    val redirectUri: String get() = "http://127.0.0.1:$port/auth/callback"

    init {
        server.executor = executor
        server.createContext("/auth/callback", ::handle)
    }

    fun start() {
        server.start()
    }

    /** Waits up to [timeoutMillis] for the browser redirect. */
    suspend fun await(): OAuthCallbackResult = withTimeout(timeoutMillis) { result.await() }

    override fun close() {
        runCatching { server.stop(0) }
        executor.shutdownNow()
        runCatching { executor.awaitTermination(1, TimeUnit.SECONDS) }
    }

    private fun handle(exchange: HttpExchange) {
        try {
            if (!exchange.requestMethod.equals("GET", ignoreCase = true)) {
                respond(exchange, 405, failurePage("Phương thức không được hỗ trợ."))
                return
            }
            if (exchange.requestURI.path != "/auth/callback") {
                respond(exchange, 404, failurePage("Đường dẫn không hợp lệ."))
                return
            }
            val parameters = OAuthCallback.parseQuery(exchange.requestURI.rawQuery)
            val parsed = OAuthCallback.parse(parameters, expectedState)
            result.complete(parsed)
            when (parsed) {
                is OAuthCallbackResult.Code -> respond(exchange, 200, successPage())
                is OAuthCallbackResult.Failure ->
                    respond(exchange, 400, failurePage(parsed.message))
            }
        } catch (t: Throwable) {
            result.complete(OAuthCallbackResult.Failure("Không xử lý được phản hồi đăng nhập."))
            runCatching { respond(exchange, 500, failurePage("Đã xảy ra lỗi.")) }
        } finally {
            exchange.close()
        }
    }

    private fun respond(exchange: HttpExchange, status: Int, html: String) {
        val bytes = html.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
        exchange.responseHeaders.add("Cache-Control", "no-store")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun successPage(): String = page(
        title = "Đăng nhập thành công",
        body = "Bạn có thể đóng tab này và quay lại DeFiles.",
    )

    private fun failurePage(message: String): String = page(
        title = "Đăng nhập không hoàn tất",
        body = escape(message),
    )

    private fun page(title: String, body: String): String = """
        <!doctype html>
        <html lang="vi"><head><meta charset="utf-8"><title>$title</title>
        <style>
        body{margin:0;height:100vh;display:flex;align-items:center;justify-content:center;
        background:#0d1117;color:#e9eef7;font-family:-apple-system,Segoe UI,sans-serif}
        main{max-width:460px;padding:40px;border-radius:18px;background:#141a23;
        border:1px solid #2b3646;text-align:center}
        h1{font-size:22px;margin:0 0 12px}p{color:#9aa7ba;line-height:1.5;margin:0}
        </style></head><body><main><h1>$title</h1><p>$body</p></main></body></html>
    """.trimIndent()

    private fun escape(value: String): String = buildString(value.length) {
        value.forEach { char ->
            when (char) {
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '&' -> append("&amp;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(char)
            }
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS: Long = 2 * 60 * 1000
    }
}

/** Opens the system browser; no Delify code runs inside the browser. */
object BrowserLauncher {
    fun open(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (Desktop.isDesktopSupported()) {
            val desktop = Desktop.getDesktop()
            if (desktop.isSupported(Desktop.Action.BROWSE)) {
                val opened = runCatching { desktop.browse(uri) }.isSuccess
                if (opened) return true
            }
        }
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val command = when {
            os.contains("mac") -> listOf("open", url)
            os.contains("win") -> listOf("rundll32", "url.dll,FileProtocolHandler", url)
            else -> listOf("xdg-open", url)
        }
        return runCatching {
            ProcessBuilder(command).start()
            true
        }.getOrDefault(false)
    }
}
