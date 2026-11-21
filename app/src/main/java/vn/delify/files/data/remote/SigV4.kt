package vn.delify.files.data.remote

import okhttp3.HttpUrl
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Minimal AWS Signature Version 4 signer for S3-compatible services.
 *
 * The clock is injectable so unit tests can produce deterministic signatures.
 * Only a fixed header set is signed: host, x-amz-content-sha256, x-amz-date and
 * (when present) x-amz-security-token.
 */
object SigV4 {
    const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private const val ALGORITHM = "AWS4-HMAC-SHA256"
    private val AMZ_DATE_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    private val DATE_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)
    private val HEX = "0123456789abcdef".toCharArray()

    /**
     * Builds the authentication headers for [method] on [url].
     *
     * Returns the x-amz-* headers that must be attached to the request plus the
     * Authorization header. The Host header is not returned because OkHttp sets it.
     */
    fun sign(
        method: String,
        url: HttpUrl,
        region: String,
        service: String,
        accessKey: String,
        secretKey: String,
        sessionToken: String? = null,
        payloadHash: String,
        now: Long = System.currentTimeMillis(),
    ): Map<String, String> {
        val instant = Instant.ofEpochMilli(now)
        val amzDate = AMZ_DATE_FORMAT.format(instant)
        val dateStamp = DATE_FORMAT.format(instant)
        val payload = payloadHash.trim().lowercase()

        val headers = sortedMapOf(
            "host" to hostHeader(url),
            "x-amz-content-sha256" to payload,
            "x-amz-date" to amzDate,
        )
        if (!sessionToken.isNullOrBlank()) {
            headers["x-amz-security-token"] = sessionToken
        }

        val canonicalHeaders = buildString {
            headers.forEach { (name, value) ->
                append(name).append(':').append(value.trim()).append('\n')
            }
        }
        val signedHeaders = headers.keys.joinToString(";")
        val canonicalRequest = buildString {
            append(method.uppercase()).append('\n')
            append(canonicalUri(url)).append('\n')
            append(canonicalQuery(url)).append('\n')
            append(canonicalHeaders).append('\n')
            append(signedHeaders).append('\n')
            append(payload)
        }
        val scope = "$dateStamp/$region/$service/aws4_request"
        val stringToSign = buildString {
            append(ALGORITHM).append('\n')
            append(amzDate).append('\n')
            append(scope).append('\n')
            append(sha256Hex(canonicalRequest.toByteArray(Charsets.UTF_8)))
        }
        val signature = hex(hmacSha256(signingKey(secretKey, dateStamp, region, service), stringToSign.toByteArray(Charsets.UTF_8)))
        val authorization = "$ALGORITHM Credential=$accessKey/$scope, " +
            "SignedHeaders=$signedHeaders, Signature=$signature"

        val result = LinkedHashMap<String, String>()
        result["x-amz-content-sha256"] = payload
        result["x-amz-date"] = amzDate
        if (!sessionToken.isNullOrBlank()) result["x-amz-security-token"] = sessionToken
        result["Authorization"] = authorization
        return result
    }

    fun sha256Hex(bytes: ByteArray): String = hex(sha256(bytes))

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun signingKey(secretKey: String, dateStamp: String, region: String, service: String): ByteArray {
        var key = ("AWS4" + secretKey).toByteArray(Charsets.UTF_8)
        key = hmacSha256(key, dateStamp.toByteArray(Charsets.UTF_8))
        key = hmacSha256(key, region.toByteArray(Charsets.UTF_8))
        key = hmacSha256(key, service.toByteArray(Charsets.UTF_8))
        return hmacSha256(key, "aws4_request".toByteArray(Charsets.UTF_8))
    }

    private fun sha256(bytes: ByteArray): ByteArray {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes)
    }

    private fun canonicalQuery(url: HttpUrl): String {
        val raw = url.encodedQuery ?: return ""
        if (raw.isEmpty()) return ""
        val parts = ArrayList<String>()
        var start = 0
        while (start <= raw.length) {
            val amp = raw.indexOf('&', start)
            val end = if (amp < 0) raw.length else amp
            if (end > start) {
                val eq = raw.indexOf('=', start)
                val hasValue = eq in start until end
                val name = raw.substring(start, if (hasValue) eq else end)
                val encodedName = encodeRawQueryComponent(name)
                parts.add(
                    if (hasValue) encodedName + "=" + encodeRawQueryComponent(raw.substring(eq + 1, end))
                    else encodedName
                )
            }
            if (amp < 0) break
            start = amp + 1
        }
        parts.sort()
        return parts.joinToString("&")
    }

    /** Re-encodes the path per AWS rules (per segment, percent escapes preserved). */
    private fun canonicalUri(url: HttpUrl): String {
        val path = url.encodedPath
        if (path.isEmpty()) return "/"
        return path.split('/').joinToString("/") { awsUriEncode(percentDecode(it)) }
    }

    /** Encodes a raw query component while preserving existing %XX escapes. */
    private fun encodeRawQueryComponent(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '%' && i + 2 < raw.length && isHex(raw[i + 1]) && isHex(raw[i + 2])) {
                sb.append('%').append(raw[i + 1].uppercaseChar()).append(raw[i + 2].uppercaseChar())
                i += 3
            } else {
                sb.append(awsUriEncode(c.toString()))
                i++
            }
        }
        return sb.toString()
    }

    /** Percent-encodes everything except RFC 3986 unreserved characters. */
    internal fun awsUriEncode(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size)
        for (byte in bytes) {
            val c = byte.toInt() and 0xff
            val unreserved = c in 'A'.code..'Z'.code ||
                c in 'a'.code..'z'.code ||
                c in '0'.code..'9'.code ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (unreserved) {
                sb.append(c.toChar())
            } else {
                sb.append('%').append(HEX[c ushr 4]).append(HEX[c and 0x0f])
            }
        }
        return sb.toString()
    }

    /** Decodes %XX escapes as UTF-8; '+' stays a literal plus. */
    internal fun percentDecode(value: String): String {
        val out = StringBuilder(value.length)
        val bytes = java.io.ByteArrayOutputStream()
        fun flush() {
            if (bytes.size() > 0) {
                out.append(String(bytes.toByteArray(), Charsets.UTF_8))
                bytes.reset()
            }
        }
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length && isHex(value[i + 1]) && isHex(value[i + 2])) {
                bytes.write((hexDigit(value[i + 1]) shl 4) or hexDigit(value[i + 2]))
                i += 3
                continue
            }
            flush()
            out.append(c)
            i++
        }
        flush()
        return out.toString()
    }

    private fun isHex(c: Char): Boolean = hexDigit(c) >= 0

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun hostHeader(url: HttpUrl): String {
        val defaultPort = if (url.scheme == "https") 443 else 80
        return if (url.port == defaultPort) url.host else "${url.host}:${url.port}"
    }

    private fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val c = byte.toInt() and 0xff
            sb.append(HEX[c ushr 4]).append(HEX[c and 0x0f])
        }
        return sb.toString()
    }
}
