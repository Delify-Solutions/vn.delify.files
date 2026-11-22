package vn.delify.files.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest

@Serializable
data class SyncUser(
    val id: String = "",
    val email: String = "",
    val displayName: String? = null,
    val createdAt: Long = 0,
)

@Serializable
data class SyncState(
    val revision: Long = 0,
    val vaultSalt: String? = null,
    val updatedAt: Long = 0,
    val quotaBytes: Long = 0,
    val usedBytes: Long = 0,
)

@Serializable
data class ProviderInfo(
    val id: String = "",
    val displayName: String = "",
    val clientId: String = "",
    val authorizationEndpoint: String = "",
    val scopes: List<String> = emptyList(),
    val redirectUris: List<String> = emptyList(),
    val extraParams: Map<String, String> = emptyMap(),
)

@Serializable
data class AuthResult(
    val token: String = "",
    val user: SyncUser = SyncUser(),
)

/** Non-2xx response. For `409` conflicts [revision] carries the server's current revision. */
class SyncHttpException(
    val status: Int,
    val code: String? = null,
    val revision: Long? = null,
    message: String = buildString {
        append("HTTP ").append(status)
        if (!code.isNullOrBlank()) append(" (").append(code).append(')')
        if (revision != null) append(" revision=").append(revision)
    },
) : IOException(message)

/**
 * HTTP client for the Delify sync service.
 *
 * Every suspend call performs its network I/O on [Dispatchers.IO]. After a successful
 * [register], [login], or [oauth] the returned JWT is stored on the client and attached
 * as `Authorization: Bearer <token>` to authenticated requests. A restored session can
 * be supplied with [token].
 */
class SyncApiClient(
    baseUrl: String = DEFAULT_BASE_URL,
    private val http: OkHttpClient = OkHttpClient(),
) {
    private val base: HttpUrl = baseUrl.trim().trimEnd('/').toHttpUrl()
    private val json: Json = defaultJson()

    @Volatile
    var token: String? = null

    /**
     * Revision from the most recent [getManifest] `ETag`, or `0` when the account has no
     * manifest yet. Internal so [SyncEngine] can use the exact revision for `If-Match`
     * without widening the public [getManifest] return type.
     */
    @Volatile
    internal var lastManifestRevision: Long? = null
        private set

    /** Registers a new account and remembers the returned JWT. */
    suspend fun register(
        email: String,
        password: String,
        deviceName: String = DEFAULT_DEVICE_NAME,
    ): AuthResult = authenticate(
        path = "auth/register",
        body = CredentialsRequest(email, password, deviceName),
    )

    /** Signs in with email/password and remembers the returned JWT. */
    suspend fun login(
        email: String,
        password: String,
        deviceName: String = DEFAULT_DEVICE_NAME,
    ): AuthResult = authenticate(
        path = "auth/login",
        body = CredentialsRequest(email, password, deviceName),
    )

    /** Providers enabled on the server; unconfigured providers are omitted. */
    suspend fun providers(): List<ProviderInfo> {
        val request = builder("auth/providers", authenticated = false).get().build()
        return perform(request) { response ->
            json.decodeFromString(ProvidersResponse.serializer(), response.bodyText()).providers
        }
    }

    /** Exchanges an OAuth authorization code for a Delify JWT. */
    suspend fun oauth(
        provider: String,
        code: String,
        codeVerifier: String,
        redirectUri: String,
        deviceName: String = DEFAULT_DEVICE_NAME,
    ): AuthResult {
        require(provider.isNotBlank()) { "provider must not be blank" }
        val url = base.newBuilder()
            .addPathSegments("auth/oauth")
            .addPathSegment(provider)
            .build()
        val request = Request.Builder().url(url)
            .post(
                json.encodeToString(
                    OAuthRequest.serializer(),
                    OAuthRequest(code, codeVerifier, redirectUri, deviceName),
                ).toRequestBody(JSON_MEDIA_TYPE),
            )
            .build()
        return rememberAuth(perform(request) { it.decodeJson<AuthResult>() })
    }

    /** Current account for the stored token. */
    suspend fun me(): SyncUser {
        val request = builder("auth/me").get().build()
        return perform(request) { response ->
            json.decodeFromString(UserResponse.serializer(), response.bodyText()).user
        }
    }

    /** Current revision, vault salt, and quota usage. */
    suspend fun state(): SyncState {
        val request = builder("sync/state").get().build()
        return perform(request) { response ->
            json.decodeFromString(SyncState.serializer(), response.bodyText())
        }
    }

    /**
     * Downloads the encrypted manifest. Returns an empty array when the account has no
     * manifest yet (HTTP 404), which is the normal state before the first push.
     */
    suspend fun getManifest(): ByteArray = withContext(Dispatchers.IO) {
        val request = builder("sync/manifest").get().build()
        http.newCall(request).execute().use { response ->
            when {
                response.code == 404 -> {
                    lastManifestRevision = 0
                    ByteArray(0)
                }
                !response.isSuccessful -> throw errorFrom(response)
                else -> {
                    lastManifestRevision = parseRevision(response.header("ETag"))
                    response.body?.bytes() ?: ByteArray(0)
                }
            }
        }
    }

    /**
     * Pushes an encrypted manifest using optimistic concurrency. [expectedRevision] is
     * sent as `If-Match`; use `0` for the first push. [vaultSalt] is the base64 salt from
     * [SyncState.vaultSalt]. Returns the new server revision and throws
     * [SyncHttpException] with [SyncHttpException.revision] set on a `409`.
     */
    suspend fun putManifest(
        bytes: ByteArray,
        expectedRevision: Long,
        vaultSalt: String?,
    ): Long {
        val builder = builder("sync/manifest")
            .header("If-Match", "\"$expectedRevision\"")
            .put(bytes.toRequestBody(OCTET_STREAM_MEDIA_TYPE))
        vaultSalt?.takeIf { it.isNotBlank() }?.let { builder.header("X-Vault-Salt", it) }
        return perform(builder.build()) { response ->
            val text = response.bodyText()
            if (text.isBlank()) {
                parseRevision(response.header("ETag"))
                    ?: throw SyncHttpException(response.code, "missing_revision")
            } else {
                val parsed = runCatching {
                    json.decodeFromString(RevisionResponse.serializer(), text)
                }.getOrNull()
                parsed?.revision
                    ?: parseRevision(response.header("ETag"))
                    ?: throw SyncHttpException(response.code, "missing_revision")
            }
        }
    }

    /** Downloads ciphertext for a content-addressed object id. */
    suspend fun getObject(id: String): ByteArray {
        val url = base.newBuilder()
            .addPathSegments("sync/objects")
            .addPathSegment(id)
            .build()
        val request = authorized(Request.Builder().url(url)).get().build()
        return perform(request) { it.body?.bytes() ?: ByteArray(0) }
    }

    /**
     * Uploads immutable ciphertext and returns its content-addressed id
     * (`sha256(bytes)`), as required by the server.
     */
    suspend fun putObject(bytes: ByteArray): String {
        val id = sha256Hex(bytes)
        val url = base.newBuilder()
            .addPathSegments("sync/objects")
            .addPathSegment(id)
            .build()
        val request = authorized(Request.Builder().url(url))
            .put(bytes.toRequestBody(OCTET_STREAM_MEDIA_TYPE))
            .build()
        return perform(request) { response ->
            val text = response.bodyText()
            if (text.isBlank()) {
                id
            } else {
                runCatching { json.decodeFromString(ObjectResponse.serializer(), text) }
                    .getOrNull()
                    ?.id
                    ?.takeIf { it.isNotBlank() }
                    ?: id
            }
        }
    }

    private suspend fun authenticate(path: String, body: CredentialsRequest): AuthResult {
        val request = builder(path, authenticated = false)
            .post(
                json.encodeToString(CredentialsRequest.serializer(), body)
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
            .build()
        return rememberAuth(perform(request) { it.decodeJson<AuthResult>() })
    }

    private fun rememberAuth(result: AuthResult): AuthResult {
        token = result.token.takeIf { it.isNotBlank() }
        return result
    }

    private fun builder(path: String, authenticated: Boolean = true): Request.Builder {
        val url = base.newBuilder().addPathSegments(path).build()
        val builder = Request.Builder().url(url)
        return if (authenticated) authorized(builder) else builder
    }

    private fun authorized(builder: Request.Builder): Request.Builder {
        token?.takeIf { it.isNotBlank() }?.let { builder.header("Authorization", "Bearer $it") }
        return builder
    }

    private suspend fun <T> perform(request: Request, block: (Response) -> T): T =
        withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw errorFrom(response)
                block(response)
            }
        }

    private inline fun <reified T> Response.decodeJson(): T =
        json.decodeFromString(bodyText())

    private fun Response.bodyText(): String = body?.string().orEmpty()

    private fun errorFrom(response: Response): SyncHttpException {
        val text = response.body?.string().orEmpty()
        val body = if (text.isBlank()) {
            null
        } else {
            runCatching { json.decodeFromString(ErrorResponse.serializer(), text) }.getOrNull()
        }
        val code = body?.code?.takeIf { it.isNotBlank() }
            ?: body?.error?.takeIf { it.isNotBlank() }
        val message = body?.message?.takeIf { it.isNotBlank() }
            ?: body?.error?.takeIf { it.isNotBlank() }
            ?: "HTTP ${response.code}"
        val revision = body?.revision ?: parseRevision(response.header("ETag"))
        return SyncHttpException(response.code, code, revision, message)
    }

    private fun parseRevision(etag: String?): Long? {
        var value = etag?.trim() ?: return null
        if (value.startsWith("W/")) value = value.substring(2).trim()
        if (value.length >= 2 && value.startsWith('"') && value.endsWith('"')) {
            value = value.substring(1, value.length - 1)
        }
        return value.toLongOrNull()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    @Serializable
    private data class CredentialsRequest(
        val email: String,
        val password: String,
        val deviceName: String,
    )

    @Serializable
    private data class OAuthRequest(
        val code: String,
        val codeVerifier: String,
        val redirectUri: String,
        val deviceName: String,
    )

    @Serializable
    private data class ProvidersResponse(val providers: List<ProviderInfo> = emptyList())

    @Serializable
    private data class UserResponse(val user: SyncUser = SyncUser())

    @Serializable
    private data class RevisionResponse(val revision: Long = 0)

    @Serializable
    private data class ObjectResponse(val id: String = "")

    @Serializable
    private data class ErrorResponse(
        val error: String? = null,
        val message: String? = null,
        val code: String? = null,
        val revision: Long? = null,
    )

    companion object {
        const val DEFAULT_BASE_URL = "http://127.0.0.1:8787"
        const val DEFAULT_DEVICE_NAME = "Delify Files"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()

        private fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
    }
}
