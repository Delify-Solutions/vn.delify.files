package vn.delify.files.data.remote

import vn.delify.files.data.Connection
import vn.delify.files.data.RemoteEntry
import vn.delify.files.data.RemoteListing
import vn.delify.files.util.humanizeError
import vn.delify.files.util.mimeTypeFor
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * WebDAV client (Nextcloud, ownCloud, Synology, generic DAV servers).
 *
 * All public methods block; callers run them on Dispatchers.IO.
 * Keys given to the public API are relative to [Connection.basePath].
 */
class WebDavClient(override val connection: Connection) : RemoteClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(300, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val authHeader: String = Credentials.basic(connection.accessKey, connection.secretKey)
    private val baseUrl: HttpUrl? = buildBaseUrl()
    private val baseNoSlash: HttpUrl? = baseUrl?.let { url ->
        val text = url.toString().trimEnd('/')
        text.toHttpUrlOrNull() ?: url
    }
    private val basePathDecoded: String = run {
        val path = baseUrl?.encodedPath?.let { SigV4.percentDecode(it) } ?: ""
        if (path.endsWith("/")) path else "$path/"
    }

    override fun list(prefix: String): RemoteListing {
        val url = urlFor(prefix)
        val body = PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(url)
            .method("PROPFIND", body)
            .header("Depth", "1")
            .header("Authorization", authHeader)
            .build()

        client.newCall(request).execute().use { response ->
            if (response.code != 207 && !response.isSuccessful) throw webdavError(response)
            val stream = response.body?.byteStream()
                ?: throw RemoteException(response.code, null, "Phản hồi rỗng từ máy chủ")
            return parseMultistatus(stream, url)
        }
    }

    override fun head(key: String): Long {
        val url = urlFor(key)
        client.newCall(request("HEAD", url)).execute().use { response ->
            if (!response.isSuccessful) throw webdavError(response)
            return response.header("Content-Length")?.toLongOrNull() ?: 0L
        }
    }

    override fun getRange(key: String, start: Long, endInclusive: Long): ByteArray {
        if (start < 0 || endInclusive < start) {
            throw RemoteException(0, null, "Khoảng byte không hợp lệ: $start-$endInclusive")
        }
        val url = urlFor(key)
        val getRequest = request("GET", url).newBuilder()
            .header("Range", "bytes=$start-$endInclusive")
            .build()
        client.newCall(getRequest).execute().use { response ->
            if (response.code != 200 && response.code != 206) throw webdavError(response)
            return response.body?.bytes() ?: ByteArray(0)
        }
    }

    override fun put(file: File, key: String, sha256Hex: String?, onProgress: (Long) -> Unit) {
        val url = urlFor(key)
        val mediaType = mimeTypeFor(file.name).toMediaTypeOrNull()
        val body = ProgressFileRequestBody(file, mediaType, onProgress)
        client.newCall(request("PUT", url, body)).execute().use { response ->
            if (!response.isSuccessful) throw webdavError(response)
        }
    }

    override fun delete(key: String) {
        val url = urlFor(key)
        client.newCall(request("DELETE", url)).execute().use { response ->
            if (!response.isSuccessful) throw webdavError(response)
        }
    }

    override fun mkdir(prefix: String) {
        if (prefix.isEmpty() && basePathDecoded == "/") return
        val url = urlFor(prefix.trimEnd('/') + "/")
        client.newCall(request("MKCOL", url, ByteArray(0).toRequestBody(null))).execute().use { response ->
            if (response.code == 405) return
            if (!response.isSuccessful) throw webdavError(response)
        }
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
            putBytes(probe, ByteArray(0))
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
        val url = urlFor(key)
        val body = bytes.toRequestBody("application/octet-stream".toMediaTypeOrNull())
        client.newCall(request("PUT", url, body)).execute().use { response ->
            if (!response.isSuccessful) throw webdavError(response)
        }
    }

    private fun request(
        method: String,
        url: HttpUrl,
        body: okhttp3.RequestBody? = null,
    ): Request = Request.Builder()
        .url(url)
        .header("Authorization", authHeader)
        .method(method, body)
        .build()

    private fun buildBaseUrl(): HttpUrl? {
        var endpoint = connection.endpoint.trim()
        if (endpoint.isEmpty()) return null
        if (!endpoint.startsWith("http://", ignoreCase = true) &&
            !endpoint.startsWith("https://", ignoreCase = true)
        ) {
            if (endpoint.contains("://")) return null
            endpoint = "https://$endpoint"
        }
        var parsed = endpoint.trimEnd('/').toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null

        val basePath = connection.basePath.trim().trim('/')
        if (basePath.isNotEmpty()) {
            parsed = parsed.newBuilder().addPathSegments(basePath).build()
        }
        val text = parsed.toString().trimEnd('/')
        val withSlash = if (text.isEmpty()) parsed.toString() else "$text/"
        return withSlash.toHttpUrlOrNull()
    }

    private fun urlFor(key: String): HttpUrl {
        val base = baseUrl ?: throw RemoteException(0, null, "Endpoint không hợp lệ: ${connection.endpoint}")
        val relative = key.trimStart('/')
        val url = if (relative.isEmpty()) {
            base
        } else {
            (baseNoSlash ?: base).newBuilder().addPathSegments(relative).build()
        }
        return if (relative.endsWith("/") && !url.encodedPath.endsWith("/")) {
            "$url/".toHttpUrl()
        } else {
            url
        }
    }

    private fun parseMultistatus(stream: java.io.InputStream, requestUrl: HttpUrl): RemoteListing {
        val entries = ArrayList<RemoteEntry>()
        val parser = newParser(stream)
        val selfPath = SigV4.percentDecode(requestUrl.encodedPath).trimEnd('/')

        var event = parser.eventType
        var inResponse = false
        var href: String? = null
        var displayName: String? = null
        var contentLength = 0L
        var lastModified = 0L
        var isCollection = false

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (localName(parser)) {
                    "response" -> {
                        inResponse = true
                        href = null
                        displayName = null
                        contentLength = 0L
                        lastModified = 0L
                        isCollection = false
                    }
                    "href" -> if (inResponse && href == null) href = readText(parser).trim()
                    "displayname" -> if (inResponse) displayName = readText(parser)
                    "getcontentlength" -> if (inResponse) contentLength = readText(parser).trim().toLongOrNull() ?: 0L
                    "getlastmodified" -> if (inResponse) lastModified = parseHttpDate(readText(parser))
                    "collection" -> if (inResponse) isCollection = true
                }
                XmlPullParser.END_TAG -> if (localName(parser) == "response") {
                    inResponse = false
                    val hrefValue = href
                    if (!hrefValue.isNullOrBlank()) {
                        val resolved = requestUrl.resolve(hrefValue)
                        val decodedPath = resolved?.encodedPath?.let { SigV4.percentDecode(it) }
                            ?: hrefValue.substringBefore('?').takeIf { it.startsWith("/") }?.let { SigV4.percentDecode(it) }
                        if (decodedPath != null && decodedPath.trimEnd('/') != selfPath) {
                            val relative = if (decodedPath.startsWith(basePathDecoded)) {
                                decodedPath.substring(basePathDecoded.length)
                            } else {
                                decodedPath.trimStart('/')
                            }
                            var key = relative
                            if (isCollection && key.isNotEmpty() && !key.endsWith("/")) key += "/"
                            if (key.isNotEmpty()) {
                                val name = displayName?.trim()?.takeIf { it.isNotEmpty() }
                                    ?: key.trimEnd('/').substringAfterLast('/')
                                entries.add(
                                    RemoteEntry(
                                        key = key,
                                        name = name,
                                        isDir = isCollection || key.endsWith("/"),
                                        size = contentLength,
                                        lastModified = lastModified,
                                    )
                                )
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
        return RemoteListing(entries, truncated = false)
    }

    private fun newParser(input: java.io.InputStream): XmlPullParser {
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

    private fun parseHttpDate(value: String?): Long {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
        try {
            val parsed = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }.parse(text)
            if (parsed != null) return parsed.time
        } catch (_: Exception) {
        }
        try {
            return Instant.parse(text).toEpochMilli()
        } catch (_: Exception) {
        }
        return 0L
    }

    private fun webdavError(response: Response): RemoteException {
        val message = response.message.ifBlank { "HTTP ${response.code}" }
        return RemoteException(response.code, null, message)
    }

    private companion object {
        const val PROPFIND_BODY =
            "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:displayname/>" +
                "<d:getcontentlength/><d:getlastmodified/><d:resourcetype/></d:prop></d:propfind>"
    }
}
