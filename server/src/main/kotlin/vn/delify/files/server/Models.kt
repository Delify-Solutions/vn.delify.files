package vn.delify.files.server

import kotlinx.serialization.Serializable

@Serializable
data class RegisterRequest(
    val email: String = "",
    val password: String = "",
    val deviceName: String? = null,
)

@Serializable
data class LoginRequest(
    val email: String = "",
    val password: String = "",
    val deviceName: String? = null,
)

@Serializable
data class OAuthLoginRequest(
    val code: String = "",
    val codeVerifier: String = "",
    val redirectUri: String = "",
    val deviceName: String? = null,
)

@Serializable
data class UserDto(
    val id: String,
    val email: String,
    val displayName: String? = null,
    val createdAt: Long,
)

@Serializable
data class AuthResponse(val token: String, val user: UserDto)

@Serializable
data class MeResponse(val user: UserDto)

@Serializable
data class PublicProviderDto(
    val id: String,
    val displayName: String,
    val clientId: String,
    val authorizationEndpoint: String,
    val scopes: List<String>,
    val redirectUris: List<String>,
    val extraParams: Map<String, String>,
)

@Serializable
data class ProvidersResponse(val providers: List<PublicProviderDto>)

@Serializable
data class SyncStateResponse(
    val revision: Long,
    val vaultSalt: String?,
    val updatedAt: Long,
    val quotaBytes: Long,
    val usedBytes: Long,
)

@Serializable
data class RevisionResponse(val revision: Long)

@Serializable
data class SaltMismatchResponse(val error: String, val revision: Long)

@Serializable
data class ObjectPutResponse(val id: String, val size: Long)

@Serializable
data class ErrorResponse(val error: String, val message: String)

@Serializable
data class QuotaExceededResponse(
    val error: String,
    val message: String,
    val quotaBytes: Long,
    val usedBytes: Long,
)

@Serializable
data class HealthResponse(val status: String)
