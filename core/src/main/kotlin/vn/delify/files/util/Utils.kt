package vn.delify.files.util

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "-"
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(Locale.US, if (value >= 100) "%.0f %s" else "%.1f %s", value, units[unit])
}

fun formatDate(epochMillis: Long): String {
    if (epochMillis <= 0) return "-"
    return SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(epochMillis))
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return ""
    val h = TimeUnit.MILLISECONDS.toHours(ms)
    val m = TimeUnit.MILLISECONDS.toMinutes(ms) % 60
    val s = TimeUnit.MILLISECONDS.toSeconds(ms) % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

private val mimeTypes = mapOf(
    "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png",
    "gif" to "image/gif", "webp" to "image/webp", "bmp" to "image/bmp",
    "heic" to "image/heic", "heif" to "image/heif", "avif" to "image/avif",
    "svg" to "image/svg+xml",
    "mp4" to "video/mp4", "m4v" to "video/x-m4v", "mov" to "video/quicktime",
    "mkv" to "video/x-matroska", "webm" to "video/webm", "avi" to "video/x-msvideo",
    "3gp" to "video/3gpp", "ts" to "video/mp2t", "m2ts" to "video/mp2t",
    "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac",
    "flac" to "audio/flac", "ogg" to "audio/ogg", "opus" to "audio/opus",
    "wav" to "audio/wav",
    "pdf" to "application/pdf", "zip" to "application/zip",
    "txt" to "text/plain", "md" to "text/markdown", "csv" to "text/csv",
    "json" to "application/json", "xml" to "application/xml",
    "html" to "text/html", "css" to "text/css", "js" to "text/javascript",
    "apk" to "application/vnd.android.package-archive",
)

fun mimeTypeFor(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
    if (ext.isEmpty()) return "application/octet-stream"
    return mimeTypes[ext] ?: "application/octet-stream"
}

private val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")
private val videoExt = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp", "avi", "ts", "m2ts")
private val audioExt = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav")

fun isImageName(name: String): Boolean = name.substringAfterLast('.', "").lowercase(Locale.US) in imageExt
fun isVideoName(name: String): Boolean = name.substringAfterLast('.', "").lowercase(Locale.US) in videoExt
fun isAudioName(name: String): Boolean = name.substringAfterLast('.', "").lowercase(Locale.US) in audioExt
fun isMediaName(name: String): Boolean = isImageName(name) || isVideoName(name) || isAudioName(name)

fun File.child(name: String): File = File(this, name)

fun safeName(name: String): String {
    val trimmed = name.trim()
    return trimmed.replace(Regex("[/\\\\\\u0000]"), "_")
}

fun joinPrefix(prefix: String, name: String): String {
    val p = if (prefix.isEmpty() || prefix.endsWith("/")) prefix else "$prefix/"
    return p + name
}

fun parentPrefix(prefix: String): String {
    if (prefix.isEmpty()) return ""
    val p = prefix.trimEnd('/')
    val idx = p.lastIndexOf('/')
    return if (idx < 0) "" else p.substring(0, idx + 1)
}

fun nameFromKey(key: String): String = key.trimEnd('/').substringAfterLast('/')

fun keyDir(key: String): String {
    val p = key.trimEnd('/')
    val idx = p.lastIndexOf('/')
    return if (idx < 0) "" else p.substring(0, idx + 1)
}

fun humanizeError(t: Throwable): String = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
