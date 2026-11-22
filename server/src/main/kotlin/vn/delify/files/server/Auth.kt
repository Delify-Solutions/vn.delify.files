package vn.delify.files.server

import at.favre.lib.crypto.bcrypt.BCrypt
import io.ktor.http.HttpStatusCode

data class ProviderIdentity(
    val provider: String,
    val providerUserId: String,
    val email: String?,
    val emailVerified: Boolean,
    val displayName: String?,
)

class AuthService(
    private val db: Database,
    private val tokens: TokenService,
) {
    private val dummyHash: String by lazy {
        BCrypt.withDefaults().hashToString(BCRYPT_COST, "invalid-login-timing-value".toCharArray())
    }

    fun register(request: RegisterRequest, now: Long = System.currentTimeMillis()): AuthResponse {
        val email = normalizeEmail(request.email)
        if (!isValidEmail(email)) {
            badRequest("invalid_email", "Enter a valid email address")
        }
        if (!isValidPassword(request.password)) {
            badRequest("invalid_password", "Password must be at least 8 characters")
        }

        val hash = BCrypt.withDefaults().hashToString(BCRYPT_COST, request.password.toCharArray())
        val user = try {
            db.createUser(email, hash, null, now)
        } catch (e: EmailAlreadyRegisteredException) {
            throw ApiException(
                HttpStatusCode.Conflict,
                "email_taken",
                "An account with this email already exists",
            )
        }
        recordDevice(user.id, request.deviceName, now)
        return AuthResponse(tokens.issue(user.id, now), user.toDto())
    }

    fun login(request: LoginRequest, now: Long = System.currentTimeMillis()): AuthResponse {
        val email = normalizeEmail(request.email)
        val user = if (email.isEmpty()) null else db.findByEmail(email)
        val storedHash = user?.passwordHash

        val passwordMatches = if (storedHash != null) {
            try {
                BCrypt.verifyer().verify(request.password.toCharArray(), storedHash).verified
            } catch (e: IllegalArgumentException) {
                false
            }
        } else {
            // Equalise the response time so unknown accounts are not distinguishable.
            BCrypt.verifyer().verify(request.password.toCharArray(), dummyHash)
            false
        }

        if (user == null || !passwordMatches) {
            unauthorized("invalid_credentials", "Invalid email or password")
        }
        recordDevice(user.id, request.deviceName, now)
        return AuthResponse(tokens.issue(user.id, now), user.toDto())
    }

    fun loginWithIdentity(
        identity: ProviderIdentity,
        deviceName: String?,
        now: Long = System.currentTimeMillis(),
    ): AuthResponse {
        val user = db.loginWithIdentity(
            provider = identity.provider,
            providerUserId = identity.providerUserId,
            verifiedEmail = identity.email?.takeIf { identity.emailVerified },
            displayName = identity.displayName,
            now = now,
        )
        recordDevice(user.id, deviceName, now)
        return AuthResponse(tokens.issue(user.id, now), user.toDto())
    }

    private fun recordDevice(userId: String, name: String?, now: Long) {
        val deviceName = name?.trim()?.take(200)?.takeIf { it.isNotEmpty() } ?: "Unknown device"
        db.insertDevice(userId, deviceName, now)
    }

    companion object {
        const val BCRYPT_COST = 12
    }
}

fun UserRecord.toDto(): UserDto = UserDto(
    id = id,
    email = email,
    displayName = displayName,
    createdAt = createdAt,
)
