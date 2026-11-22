package vn.delify.files.server

import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import java.nio.charset.StandardCharsets
import java.util.Date

class TokenService(secret: String) {
    private val algorithm: Algorithm
    private val verifier: JWTVerifier

    init {
        require(secret.toByteArray(StandardCharsets.UTF_8).size >= 32) {
            "JWT secret must be at least 32 bytes"
        }
        algorithm = Algorithm.HMAC256(secret)
        verifier = JWT.require(algorithm).withIssuer(ISSUER).build()
    }

    fun issue(userId: String, now: Long = System.currentTimeMillis()): String =
        JWT.create()
            .withIssuer(ISSUER)
            .withSubject(userId)
            .withIssuedAt(Date(now))
            .withExpiresAt(Date(now + TOKEN_LIFETIME_MILLIS))
            .sign(algorithm)

    /** Returns the user id for a valid token, or null for any invalid/expired token. */
    fun verify(token: String): String? = try {
        verifier.verify(token).subject?.takeIf { it.isNotBlank() }
    } catch (e: JWTVerificationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    companion object {
        const val ISSUER = "delify-files"
        private const val TOKEN_LIFETIME_MILLIS = 30L * 24 * 60 * 60 * 1000
    }
}
