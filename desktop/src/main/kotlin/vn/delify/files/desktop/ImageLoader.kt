package vn.delify.files.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.loadImageBitmap
import java.io.ByteArrayInputStream
import java.io.File

/** Decodes brand logos (classpath) and user images with a small cache. */
object ImageLoader {
    private val resources = HashMap<String, ImageBitmap?>()

    @Synchronized
    fun logo(presetId: String): ImageBitmap? = resources.getOrPut(presetId) {
        val stream = ImageLoader::class.java.classLoader
            .getResourceAsStream("logos/logo_$presetId.png")
            ?: return@getOrPut null
        runCatching { stream.use { loadImageBitmap(it) } }.getOrNull()
    }

    fun fromBytes(bytes: ByteArray): ImageBitmap? =
        runCatching { ByteArrayInputStream(bytes).use { loadImageBitmap(it) } }.getOrNull()

    fun fromFile(file: File): ImageBitmap? = runCatching {
        file.inputStream().use { loadImageBitmap(it) }
    }.getOrNull()
}
