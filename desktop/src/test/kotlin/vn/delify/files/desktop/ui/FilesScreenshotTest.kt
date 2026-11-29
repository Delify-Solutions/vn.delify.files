package vn.delify.files.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.delify.files.data.Connection
import vn.delify.files.data.ProviderType
import vn.delify.files.desktop.DelifyTheme
import vn.delify.files.desktop.GlassBackdrop
import vn.delify.files.desktop.StoredConnection
import java.io.File

/** Renders the drive list offscreen; the Files tab must never show local disk paths. */
class FilesScreenshotTest {
    @Test
    fun rendersRemoteDrives() {
        val drives = listOf(
            StoredConnection(
                connection = Connection(
                    id = "r2",
                    name = "R2 production",
                    type = ProviderType.S3,
                    endpoint = "https://acc.r2.cloudflarestorage.com",
                    bucket = "defiles",
                    encryptUploads = true,
                ),
                presetId = "cloudflare_r2",
            ),
            StoredConnection(
                connection = Connection(
                    id = "telegram-saved",
                    name = "Telegram Saved Messages",
                    type = ProviderType.TELEGRAM,
                ),
                presetId = "telegram",
            ),
        )
        val scene = ImageComposeScene(width = 1000, height = 620, density = Density(1f)) {
            DelifyTheme {
                Box(Modifier.fillMaxSize()) {
                    GlassBackdrop()
                    FilesScreen(connections = drives, onOpenRemote = {}, onAddStorage = {})
                }
            }
        }
        try {
            val data = scene.render().encodeToData(EncodedImageFormat.PNG) ?: error("cannot encode screenshot")
            val target = File("/tmp/desktop_drives.png")
            target.writeBytes(data.bytes)
            assertTrue(target.length() > 2000)
        } finally {
            scene.close()
        }
    }
}
