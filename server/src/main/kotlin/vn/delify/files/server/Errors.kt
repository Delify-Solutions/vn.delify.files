package vn.delify.files.server

import io.ktor.http.HttpStatusCode

class ApiException(
    val status: HttpStatusCode,
    val code: String,
    override val message: String,
) : RuntimeException(message)

class EmailAlreadyRegisteredException : RuntimeException("email already registered")

class QuotaExceededException(
    val quotaBytes: Long,
    val usedBytes: Long,
) : RuntimeException("quota exceeded")

class OAuthFailureException(message: String) : RuntimeException(message)

fun badRequest(code: String = "invalid_request", message: String = "Invalid request"): Nothing =
    throw ApiException(HttpStatusCode.BadRequest, code, message)

fun unauthorized(code: String = "unauthorized", message: String = "Authentication required"): Nothing =
    throw ApiException(HttpStatusCode.Unauthorized, code, message)

fun notFound(code: String = "not_found", message: String = "Not found"): Nothing =
    throw ApiException(HttpStatusCode.NotFound, code, message)

fun payloadTooLarge(code: String = "payload_too_large", message: String = "Request body is too large"): Nothing =
    throw ApiException(HttpStatusCode.PayloadTooLarge, code, message)
