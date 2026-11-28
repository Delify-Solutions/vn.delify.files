package vn.delify.files.server

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Server-side OAuth relay for providers that reject custom redirect schemes.
 *
 * Google only accepts `https://` redirect URIs, so an app cannot receive the
 * authorization code directly. The app asks this server to start the flow; the provider
 * redirects to `…/auth/relay/callback`, the server finishes PKCE + code exchange, then
 * bounces back to the app scheme with a one-time code the app redeems for its JWT.
 *
 * The relay owns its PKCE pair; the app never talks to the provider, so there is exactly
 * one PKCE layer. Nothing in this flow touches the vault passphrase.
 */
fun Application.configureOAuthRelay(
    config: ServerConfig,
    oauth: OAuthService,
    auth: AuthService,
) {
    val relay = OAuthRelay(config)

    routing {
        route("/auth/relay") {
            /** Step 1: the app registers the callback it can receive; gets the provider URL. */
            post("/start") {
                val body = call.receiveLimitedJson<RelayStartRequest>(MAX_JSON_BYTES, ServerJson)
                val providerId = body.provider.lowercase(Locale.ROOT)
                val provider = config.providers[providerId]
                    ?: notFound("provider_not_configured", "This sign-in provider is not configured")
                if (!isAllowedAppRedirect(body.appRedirect, config.oauthRedirectUris)) {
                    badRequest("invalid_redirect_uri", "The app redirect URI is not allowed")
                }

                val state = relay.begin(
                    providerId = providerId,
                    deviceName = body.deviceName.ifBlank { "DeFiles" },
                    appRedirect = body.appRedirect,
                    scope = body.scope.ifBlank {
                        provider.scopes.filter { it.isNotBlank() }.joinToString(" ")
                    },
                )
                val url = buildString {
                    append(provider.authorizationEndpoint)
                    append('?').append("response_type=code")
                    append('&').append("client_id=").append(enc(provider.clientId))
                    append('&').append("redirect_uri=").append(enc(relay.callbackUri()))
                    append('&').append("scope=").append(enc(relay.scopeOf(state)))
                    append('&').append("state=").append(enc(state))
                    append('&').append("code_challenge=").append(enc(relay.challengeOf(state)))
                    append('&').append("code_challenge_method=S256")
                    provider.extraParams.forEach { (key, value) ->
                        if (key.isNotBlank()) append('&').append(enc(key)).append('=').append(enc(value))
                    }
                }
                call.respond(RelayStartResponse(state = state, url = url))
            }

            /** Step 2: the provider redirects here with the authorization code. */
            get("/callback") {
                val state = call.request.queryParameters["state"]
                val error = call.request.queryParameters["error"]
                val code = call.request.queryParameters["code"]
                val link = state?.let(relay::take)
                if (link == null) {
                    call.respondText(
                        page("Phiên đăng nhập đã hết hạn", "Hãy quay lại ứng dụng DeFiles và thử lại."),
                        ContentType.Text.Html,
                        HttpStatusCode.Gone,
                    )
                    return@get
                }
                if (error != null || code.isNullOrBlank()) {
                    call.respondText(
                        page("Đăng nhập bị huỷ", "Hãy quay lại ứng dụng DeFiles và thử lại."),
                        ContentType.Text.Html,
                        HttpStatusCode.BadRequest,
                    )
                    return@get
                }

                val response = try {
                    val identity = oauth.authenticate(
                        providerId = link.providerId,
                        request = OAuthLoginRequest(
                            code = code,
                            codeVerifier = link.verifier,
                            redirectUri = relay.callbackUri(),
                            deviceName = link.deviceName,
                        ),
                    )
                    auth.loginWithIdentity(identity, link.deviceName)
                } catch (e: ApiException) {
                    call.respondText(
                        page("Không đăng nhập được", "Nhà cung cấp từ chối hoặc phiên đã hết hạn. Thử lại từ ứng dụng."),
                        ContentType.Text.Html,
                        HttpStatusCode.Unauthorized,
                    )
                    return@get
                } catch (e: Exception) {
                    call.respondText(
                        page("Không đăng nhập được", "Hãy quay lại ứng dụng DeFiles và thử lại."),
                        ContentType.Text.Html,
                        HttpStatusCode.Unauthorized,
                    )
                    return@get
                }

                val oneTime = relay.issue(response.token)
                call.response.header(
                    "Location",
                    buildString {
                        append(link.appRedirect)
                        append(if (link.appRedirect.contains('?')) '&' else '?')
                        append("code=").append(oneTime)
                        append("&state=").append(enc(state))
                    },
                )
                call.respond(HttpStatusCode.Found, "")
            }

            /** Step 3: the app exchanges the one-time code for its JWT. */
            post("/redeem") {
                val body = call.receiveLimitedJson<RelayRedeemRequest>(MAX_JSON_BYTES, ServerJson)
                val token = relay.redeem(body.code)
                    ?: unauthorized("relay_code_invalid", "Sign-in code is invalid or already used")
                call.respond(RelayRedeemResponse(token))
            }

            /** Fallback for browsers that refuse to open custom schemes. */
            get("/finish") {
                call.respondText(
                    page("Đăng nhập thành công", "Quay lại ứng dụng DeFiles để tiếp tục."),
                    ContentType.Text.Html,
                )
            }
        }

        get("/auth/relay") {
            call.respondText(
                page("DeFiles", "Hãy bắt đầu đăng nhập từ ứng dụng DeFiles."),
                ContentType.Text.Html,
            )
        }
    }
}

@Serializable
data class RelayStartRequest(
    val provider: String = "",
    val scope: String = "",
    val deviceName: String = "DeFiles",
    val appRedirect: String = "",
)

@Serializable
data class RelayStartResponse(val state: String, val url: String)

@Serializable
data class RelayRedeemRequest(val code: String = "")

@Serializable
data class RelayRedeemResponse(val token: String)

private class PendingLink(
    val providerId: String,
    val deviceName: String,
    val appRedirect: String,
    val scope: String,
    val verifier: String,
    val challenge: String,
)

/**
 * In-memory handoff between the provider callback and the app.
 *
 * Single-node only: a multi-instance deployment needs a shared store (Redis) or sticky
 * routing, which the README calls out.
 */
private class OAuthRelay(private val config: ServerConfig) {
    private val random = SecureRandom()
    private val pending = ConcurrentHashMap<String, PendingEntry>()
    private val codes = ConcurrentHashMap<String, CodeEntry>()

    private class PendingEntry(val link: PendingLink) {
        val createdAt: Long = System.currentTimeMillis()
    }

    private class CodeEntry(val token: String) {
        val createdAt: Long = System.currentTimeMillis()
    }

    fun callbackUri(): String =
        (config.publicUrl ?: "http://127.0.0.1:${config.port}").trimEnd('/') + "/auth/relay/callback"

    /** Registers a pending sign-in and returns the `state` value. */
    fun begin(providerId: String, deviceName: String, appRedirect: String, scope: String): String {
        prune()
        val verifier = randomToken()
        val state = randomToken()
        pending[state] = PendingEntry(
            PendingLink(
                providerId = providerId,
                deviceName = deviceName,
                appRedirect = appRedirect,
                scope = scope,
                verifier = verifier,
                challenge = s256(verifier),
            ),
        )
        return state
    }

    fun scopeOf(state: String): String = pending[state]?.link?.scope.orEmpty()

    fun challengeOf(state: String): String = pending[state]?.link?.challenge.orEmpty()

    fun take(state: String): PendingLink? {
        prune()
        return pending.remove(state)?.link
    }

    fun issue(token: String): String {
        prune()
        val code = randomToken()
        codes[code] = CodeEntry(token)
        return code
    }

    fun redeem(code: String): String? {
        prune()
        return codes.remove(code)?.token
    }

    private fun prune() {
        val now = System.currentTimeMillis()
        pending.entries.removeIf { now - it.value.createdAt > PENDING_TTL_MS }
        codes.entries.removeIf { now - it.value.createdAt > REDEEM_TTL_MS }
    }

    private fun randomToken(): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun s256(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    companion object {
        const val PENDING_TTL_MS = 10 * 60 * 1000L
        const val REDEEM_TTL_MS = 2 * 60 * 1000L
    }
}

private fun enc(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

private fun isAllowedAppRedirect(uri: String, allowlist: Collection<String>): Boolean {
    if (allowlist.any { it == uri }) return true
    return uri == "delifyfiles://auth/callback"
}

private fun page(title: String, body: String): String = buildString {
    append("<!doctype html><meta charset=\"utf-8\">")
    append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
    append("<title>").append(title).append("</title>")
    append("<body style=\"font-family:system-ui;padding:28px;line-height:1.5\">")
    append("<h2 style=\"margin:0 0 8px\">").append(title).append("</h2>")
    append("<p style=\"margin:0;color:#666\">").append(body).append("</p>")
}
