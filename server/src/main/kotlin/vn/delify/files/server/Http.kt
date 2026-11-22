package vn.delify.files.server

import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Base64

const val MAX_JSON_BYTES = 64L * 1024
const val MAX_MANIFEST_BYTES = 32L * 1024 * 1024

data class ReceivedFile(val size: Long, val sha256: String)

suspend fun ApplicationCall.receiveLimitedBytes(maxBytes: Long): ByteArray {
    val declared = request.contentLength()
    if (declared != null && declared > maxBytes) payloadTooLarge()
    return withContext(Dispatchers.IO) {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        receiveChannel().toInputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) payloadTooLarge()
                output.write(buffer, 0, read)
            }
        }
        output.toByteArray()
    }
}

suspend inline fun <reified T> ApplicationCall.receiveLimitedJson(maxBytes: Long, json: Json): T {
    val bytes = receiveLimitedBytes(maxBytes)
    return try {
        json.decodeFromString<T>(String(bytes, Charsets.UTF_8))
    } catch (e: SerializationException) {
        badRequest("invalid_json", "Request body is not valid JSON")
    } catch (e: IllegalArgumentException) {
        badRequest("invalid_json", "Request body is not valid JSON")
    }
}

suspend fun ApplicationCall.receiveToFile(target: Path, maxBytes: Long): ReceivedFile {
    val declared = request.contentLength()
    if (declared != null && declared > maxBytes) payloadTooLarge()
    Files.createDirectories(target.toAbsolutePath().parent)
    return withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        receiveChannel().toInputStream().use { input ->
            Files.newOutputStream(
                target,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
            ).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        payloadTooLarge("quota_exceeded", "Upload exceeds the account quota")
                    }
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
        }
        ReceivedFile(total, digest.digest().toHex())
    }
}

fun ApplicationCall.bearerToken(): String? {
    val header = request.headers[HttpHeaders.Authorization] ?: return null
    if (!header.startsWith("Bearer ", ignoreCase = true)) return null
    return header.substring(7).trim().takeIf { it.isNotEmpty() }
}

fun ApplicationCall.requireUser(tokens: TokenService, db: Database): UserRecord {
    val token = bearerToken()
        ?: unauthorized("unauthorized", "Missing bearer token")
    val userId = tokens.verify(token)
        ?: unauthorized("invalid_token", "Invalid or expired token")
    return db.findById(userId)
        ?: unauthorized("invalid_token", "Invalid or expired token")
}

private val QUOTED_REVISION = Regex("^(?:W/)?\"(\\d{1,18})\"$")
private val BARE_REVISION = Regex("^(\\d{1,18})$")

fun parseIfMatchRevision(value: String?): Long? {
    val trimmed = value?.trim() ?: return null
    QUOTED_REVISION.matchEntire(trimmed)?.let { match ->
        return match.groupValues[1].toLongOrNull()
    }
    BARE_REVISION.matchEntire(trimmed)?.let { match ->
        return match.groupValues[1].toLongOrNull()
    }
    return null
}

/** Returns the header as sent plus its decoded bytes, or null when invalid. */
fun parseVaultSalt(value: String?): Pair<String, ByteArray>? {
    val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (raw.length > 512) return null
    val bytes = try {
        Base64.getDecoder().decode(raw)
    } catch (e: IllegalArgumentException) {
        try {
            Base64.getUrlDecoder().decode(raw)
        } catch (e2: IllegalArgumentException) {
            return null
        }
    }
    if (bytes.isEmpty() || bytes.size > 256) return null
    return raw to bytes
}

fun ByteArray.toHex(): String {
    val chars = CharArray(size * 2)
    val digits = "0123456789abcdef"
    for (i in indices) {
        val value = this[i].toInt() and 0xff
        chars[i * 2] = digits[value ushr 4]
        chars[i * 2 + 1] = digits[value and 0x0f]
    }
    return String(chars)
}
