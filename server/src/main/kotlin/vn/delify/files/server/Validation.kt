package vn.delify.files.server

import java.util.Locale

private val EMAIL_PATTERN = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
private val PKCE_VERIFIER_PATTERN = Regex("^[A-Za-z0-9._~-]{43,128}$")
private val SHA256_HEX = Regex("^[a-f0-9]{64}$")

fun normalizeEmail(raw: String): String = raw.trim().lowercase(Locale.ROOT)

fun isValidEmail(email: String): Boolean = email.length in 3..320 && EMAIL_PATTERN.matches(email)

fun isValidPassword(password: String): Boolean = password.length in 8..1024

fun isValidPkceVerifier(verifier: String): Boolean = PKCE_VERIFIER_PATTERN.matches(verifier)

fun isValidObjectId(id: String): Boolean = SHA256_HEX.matches(id)
