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
import vn.delify.files.desktop.ConnectionsRepository
import vn.delify.files.desktop.DelifyTheme
import vn.delify.files.desktop.GlassBackdrop
import vn.delify.files.desktop.StoredConnection
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Renders the storage list (including the new Telegram card) offscreen so the desktop
 * layout can be checked without a window server.
 */
class StoragesScreenshotTest {
    @Test
    fun rendersTelegramStorageCard() {
        val dir = createTempDirectory("defiles-storages").toFile()
        val repository = ConnectionsRepository(File(dir, "connections.json"))
        repository.save(
            StoredConnection(
                connection = Connection(
                    id = "s3-demo",
                    name = "R2 production",
                    type = ProviderType.S3,
                    endpoint = "https://acc.r2.cloudflarestorage.com",
                    bucket = "defiles",
                    accessKey = "AKIA…",
                    secretKey = "secret",
                ),
                presetId = "cloudflare_r2",
            ),
        )

        val scene = ImageComposeScene(width = 1000, height = 700, density = Density(1f)) {
            DelifyTheme {
                Box(Modifier.fillMaxSize()) {
                    GlassBackdrop()
                    StoragesScreen(
                        connections = repository.items.value,
                        repository = repository,
                        onOpenRemote = {},
                    )
                }
            }
        }
        try {
            val image = scene.render()
            val data = image.encodeToData(EncodedImageFormat.PNG) ?: error("cannot encode screenshot")
            val target = File("/tmp/desktop_storages_telegram.png")
            target.writeBytes(data.bytes)
            assertTrue("screenshot must not be empty", target.length() > 2000)
        } finally {
            scene.close()
            dir.deleteRecursively()
        }
    }
}
