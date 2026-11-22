package vn.delify.files.data.remote

import vn.delify.files.data.Connection
import vn.delify.files.data.RemoteEntry
import vn.delify.files.data.RemoteListing
import vn.delify.files.util.humanizeError
import vn.delify.files.util.mimeTypeFor
import vn.delify.files.util.nameFromKey
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * S3-compatible client (AWS S3, Backblaze B2, MinIO, Cloudflare R2...).
 *
 * All public methods block; callers run them on Dispatchers.IO.
 * Keys given to the public API are relative to [Connection.basePath]; basePath
 * is applied transparently to every request.
 */
class S3Client(override val connection: Connection) : RemoteClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(300, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val bucket: String = connection.bucket.trim().trim('/')
    private val region: String = run {
        val explicit = connection.region.trim()
        if (explicit.isNotEmpty()) return@run explicit
        val host = normalizeEndpoint(connection.endpoint)?.host.orEmpty()
        val b2 = Regex("^s3\\.([a-z0-9-]+)\\.backblazeb2\\.com$").find(host)?.groupValues?.getOrNull(1)
        when {
            b2 != null -> b2
            host.endsWith("r2.cloudflarestorage.com") -> "auto"
            else -> "us-east-1"
        }
    }
    private val basePath: String = normalizeBasePath(connection.basePath)
    private val rootUrl: HttpUrl? = normalizeEndpoint(connection.endpoint)?.let(::buildRoot)

    override fun list(prefix: String): RemoteListing {
        val root = requireRoot()
        val fullPrefix = fullKey(prefix)
        val entries = ArrayList<RemoteEntry>()
        var token: String? = null
        var more = false
        var pages = 0
        do {
            val builder = root.newBuilder()
                .addEncodedQueryParameter("list-type", "2")
                .addEncodedQueryParameter("prefix", SigV4.awsUriEncode(fullPrefix))
                .addEncodedQueryParameter("delimiter", "%2F")
                .addEncodedQueryParameter("max-keys", "1000")
            token?.let { builder.addEncodedQueryParameter("continuation-token", SigV4.awsUriEncode(it)) }
            val url = builder.build()
            client.newCall(signedRequest("GET", url, SigV4.EMPTY_SHA256)).execute().use { response ->
                if (!response.isSuccessful) throw toRemoteException(response)
                val body = response.body ?: throw RemoteException(response.code, null, "Phản hồi rỗng từ máy chủ")
                val page = parseListing(body.byteStream(), fullPrefix)
                entries.addAll(page.entries)
                more = page.truncated
                token = page.nextToken
            }
            pages++
        } while (token != null && pages < 10)
        return RemoteListing(entries, truncated = more && token != null)
    }

    override fun head(key: String): Long {
        val url = objectUrl(fullKey(key))
        client.newCall(signedRequest("HEAD", url, SigV4.EMPTY_SHA256)).execute().use { response ->
            if (!response.isSuccessful) throw toRemoteException(response)
            return response.header("Content-Length")?.toLongOrNull() ?: 0L
        }
    }

    override fun getRange(key: String, start: Long, endInclusive: Long): ByteArray {
        if (start < 0 || endInclusive < start) {
            throw RemoteException(0, null, "Khoảng byte không hợp lệ: $start-$endInclusive")
        }
        val url = objectUrl(fullKey(key))
        val request = signedRequest("GET", url, SigV4.EMPTY_SHA256)
            .newBuilder()
            .header("Range", "bytes=$start-$endInclusive")
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200 && response.code != 206) throw toRemoteException(response)
            return response.body?.bytes() ?: ByteArray(0)
        }
    }

    override fun put(file: File, key: String, sha256Hex: String?, onProgress: (Long) -> Unit) {
        val payloadHash = sha256Hex?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: sha256OfFile(file)
        val url = objectUrl(fullKey(key))
        val mediaType = mimeTypeFor(key.trimEnd('/').substringAfterLast('/')).toMediaTypeOrNull()
        val body = ProgressFileRequestBody(file, mediaType, onProgress)
        client.newCall(signedRequest("PUT", url, payloadHash, body)).execute().use { response ->
            if (!response.isSuccessful) throw toRemoteException(response)
        }
    }

    override fun delete(key: String) {
        val url = objectUrl(fullKey(key))
        client.newCall(signedRequest("DELETE", url, SigV4.EMPTY_SHA256)).execute().use { response ->
            if (!response.isSuccessful) throw toRemoteException(response)
        }
    }

    override fun mkdir(prefix: String) {
        var key = fullKey(prefix)
        if (key.isEmpty()) return
        if (!key.endsWith("/")) key += "/"
        putBytes(key, ByteArray(0))
    }

    override fun test(log: (String) -> Unit): Boolean {
        var ok = true

        try {
            list("")
            log("Đọc danh sách: OK")
        } catch (t: Throwable) {
            ok = false
            log("Đọc danh sách: lỗi ${humanizeError(t)}")
        }

        val probe = "_zipfiles_probe_${System.currentTimeMillis()}"
        var created = false
        try {
            putBytes(fullKey(probe), ByteArray(0))
            created = true
            log("Ghi thử: OK")
        } catch (t: Throwable) {
            ok = false
            log("Ghi thử: lỗi ${humanizeError(t)}")
        }

        try {
            delete(probe)
            created = false
            log("Xoá thử: OK")
        } catch (t: Throwable) {
            ok = false
            log("Xoá thử: lỗi ${humanizeError(t)}")
        } finally {
            if (created) runCatching { delete(probe) }
        }

        return ok
    }

    override fun close() {
        runCatching { client.dispatcher.executorService.shutdown() }
        runCatching { client.connectionPool.evictAll() }
    }

    // ---------------------------------------------------------------- internals

    private fun putBytes(key: String, bytes: ByteArray) {
        val url = objectUrl(key)
        val body = bytes.toRequestBody("application/octet-stream".toMediaTypeOrNull())
        client.newCall(signedRequest("PUT", url, SigV4.sha256Hex(bytes), body)).execute().use { response ->
            if (!response.isSuccessful) throw toRemoteException(response)
        }
    }

    private fun signedRequest(
        method: String,
        url: HttpUrl,
        payloadHash: String,
        body: RequestBody? = null,
    ): Request {
        val headers = SigV4.sign(
            method = method,
            url = url,
            region = region,
            service = "s3",
            accessKey = connection.accessKey,
            secretKey = connection.secretKey,
            sessionToken = connection.sessionToken,
            payloadHash = payloadHash,
        )
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        return builder.method(method, body).build()
    }

    private fun requireRoot(): HttpUrl =
        rootUrl ?: throw RemoteException(0, null, "Endpoint không hợp lệ: ${connection.endpoint}")

    private fun objectUrl(fullKey: String): HttpUrl {
        val root = requireRoot()
        val key = fullKey.trimStart('/')
        return if (key.isEmpty()) root else root.newBuilder().addPathSegments(key).build()
    }

    private fun fullKey(key: String): String = basePath + key.trimStart('/')

    private fun relativeKey(key: String): String =
        if (basePath.isNotEmpty() && key.startsWith(basePath)) key.substring(basePath.length) else key

    private fun normalizeBasePath(raw: String): String {
        val trimmed = raw.trim().trim('/')
        return if (trimmed.isEmpty()) "" else "$trimmed/"
    }

    private fun normalizeEndpoint(raw: String): HttpUrl? {
        var value = raw.trim()
        if (value.isEmpty()) return null
        if (!value.startsWith("http://", ignoreCase = true) &&
            !value.startsWith("https://", ignoreCase = true)
        ) {
            if (value.contains("://")) return null
            value = "https://$value"
        }
        val parsed = value.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        return parsed.toString().trimEnd('/').toHttpUrlOrNull()
    }

    private fun buildRoot(endpoint: HttpUrl): HttpUrl {
        if (connection.pathStyle || bucket.isEmpty()) {
            return if (bucket.isEmpty()) endpoint else endpoint.newBuilder().addPathSegment(bucket).build()
        }
        return endpoint.newBuilder().host("$bucket.${endpoint.host}").build()
    }

    private fun parseListing(input: InputStream, fullPrefix: String): Page {
        val entries = ArrayList<RemoteEntry>()
        var truncated = false
        var nextToken: String? = null

        val parser = newParser(input)
        var event = parser.eventType
        var inCommonPrefixes = false
        var inContents = false
        var fileKey: String? = null
        var fileSize = 0L
        var fileModified = 0L
        var commonPrefix: String? = null

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (localName(parser)) {
                    "commonprefixes" -> {
                        inCommonPrefixes = true
                        commonPrefix = null
                    }
                    "contents" -> {
                        inContents = true
                        fileKey = null
                        fileSize = 0L
                        fileModified = 0L
                    }
                    "prefix" -> if (inCommonPrefixes) commonPrefix = readText(parser)
                    "key" -> if (inContents) fileKey = readText(parser)
                    "size" -> if (inContents) fileSize = readText(parser).trim().toLongOrNull() ?: 0L
                    "lastmodified" -> if (inContents) fileModified = parseIso8601(readText(parser))
                    "istruncated" -> truncated = readText(parser).trim().equals("true", ignoreCase = true)
                    "nextcontinuationtoken" -> nextToken = readText(parser).trim().ifEmpty { null }
                }
                XmlPullParser.END_TAG -> when (localName(parser)) {
                    "commonprefixes" -> {
                        inCommonPrefixes = false
                        val prefixValue = commonPrefix
                        if (!prefixValue.isNullOrBlank() && prefixValue != fullPrefix) {
                            val relative = relativeKey(prefixValue)
                            if (relative.isNotEmpty()) {
                                entries.add(
                                    RemoteEntry(
                                        key = relative,
                                        name = nameFromKey(relative),
                                        isDir = true,
                                        size = 0L,
                                        lastModified = 0L,
                                    )
                                )
                            }
                        }
                        commonPrefix = null
                    }
                    "contents" -> {
                        inContents = false
                        val keyValue = fileKey
                        if (!keyValue.isNullOrBlank() && keyValue != fullPrefix) {
                            val relative = relativeKey(keyValue)
                            if (relative.isNotEmpty()) {
                                entries.add(
                                    RemoteEntry(
                                        key = relative,
                                        name = nameFromKey(relative),
                                        isDir = false,
                                        size = fileSize,
                                        lastModified = fileModified,
                                    )
                                )
                            }
                        }
                        fileKey = null
                    }
                }
            }
            event = parser.next()
        }
        return Page(entries, truncated, nextToken)
    }

    private fun newParser(input: InputStream): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(input, null)
        return parser
    }

    private fun localName(parser: XmlPullParser): String =
        (parser.name ?: "").substringAfter(':').lowercase(Locale.US)

    private fun readText(parser: XmlPullParser): String {
        val event = parser.next()
        return if (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT) parser.text ?: "" else ""
    }

    private fun parseIso8601(value: String?): Long {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
        try {
            return Instant.parse(text).toEpochMilli()
        } catch (_: Exception) {
        }
        try {
            return OffsetDateTime.parse(text).toInstant().toEpochMilli()
        } catch (_: Exception) {
        }
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
        )
        for (pattern in formats) {
            try {
                val parsed = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }.parse(text)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    private fun toRemoteException(response: Response): RemoteException {
        val status = response.code
        val bodyText = try {
            response.body?.string()
        } catch (_: IOException) {
            null
        }
        var code: String? = null
        var message: String? = null
        var requestId: String? = null
        if (!bodyText.isNullOrBlank() && bodyText.trimStart().startsWith("<")) {
            try {
                val parser = newParser(bodyText.byteInputStream())
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG) {
                        when (localName(parser)) {
                            "code" -> code = readText(parser).trim().ifEmpty { null }
                            "message" -> message = readText(parser).trim().ifEmpty { null }
                            "requestid" -> requestId = readText(parser).trim().ifEmpty { null }
                        }
                    }
                    event = parser.next()
                }
            } catch (_: Exception) {
            }
        }

        val base = message ?: response.message.ifBlank { "HTTP $status" }
        val builder = StringBuilder(base)
        if (!requestId.isNullOrBlank()) builder.append(" [RequestId: ").append(requestId).append(']')
        val normalizedCode = code?.lowercase(Locale.US)
        when {
            normalizedCode == "signaturedoesnotmatch" ||
                normalizedCode == "invalidaccesskeyid" ->
                builder.append(" - Sai Access key hoặc Secret key (chữ ký không khớp)")
            status == 401 ->
                builder.append(" - Key không hợp lệ hoặc là master key (B2 không hỗ trợ master key cho S3 API)")
            status == 403 && normalizedCode == "accessdenied" ->
                builder.append(" - Thiếu quyền (listFiles/readFiles/writeFiles/deleteFiles)")
            status == 403 ->
                builder.append(" - Bị từ chối (kiểm tra quyền bucket/prefix của key)")
            status == 404 ->
                builder.append(" - Không tìm thấy bucket hoặc object")
        }
        return RemoteException(status, code, builder.toString())
    }

    private fun sha256OfFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (byte in this) {
            val value = byte.toInt() and 0xff
            sb.append(HEX_CHARS[value ushr 4]).append(HEX_CHARS[value and 0x0f])
        }
        return sb.toString()
    }

    private data class Page(
        val entries: List<RemoteEntry>,
        val truncated: Boolean,
        val nextToken: String?,
    )

    private companion object {
        const val HEX_CHARS = "0123456789abcdef"
    }
}

/** Streaming file body with upload progress, shared with [WebDavClient]. */
internal class ProgressFileRequestBody(
    private val file: File,
    private val mediaType: okhttp3.MediaType?,
    private val onProgress: (Long) -> Unit,
) : RequestBody() {
    override fun contentType(): okhttp3.MediaType? = mediaType

    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
        var uploaded = 0L
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                sink.write(buffer, 0, read)
                uploaded += read
                onProgress(uploaded)
            }
        }
    }
}
