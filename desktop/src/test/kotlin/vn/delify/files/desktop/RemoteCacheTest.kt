package vn.delify.files.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import vn.delify.files.data.RemoteEntry
import java.io.File
import kotlin.io.path.createTempDirectory

class RemoteCacheTest {
    @Test
    fun roundTripsPagesAndToleratesCorruption() {
        val temp = createTempDirectory("defiles-cache").toFile()
        RemoteCache.rootOverride = File(temp, "cache")
        try {
            val entries = listOf(
                RemoteEntry("tg/1/a/10/a.txt", "a.txt", false, 10, 1_700_000_000_000),
                RemoteEntry("tg/2/b/20/b.pdf", "b.pdf", false, 20, 1_700_000_100_000),
            )
            RemoteCache.save("telegram-saved", "", entries, "1", serverCursor = 42)

            val page = RemoteCache.load("telegram-saved", "")
            assertEquals(2, page?.entries?.size)
            assertEquals("a.txt", page?.entries?.first()?.name)
            assertEquals("1", page?.nextCursor)
            assertEquals(42L, page?.serverCursor)

            RemoteCache.clear("telegram-saved")
            assertNull(RemoteCache.load("telegram-saved", ""))

            File(File(temp, "cache"), "remote-broken.json").writeText("{not json")
            assertNull(RemoteCache.load("broken", ""))
        } finally {
            RemoteCache.rootOverride = null
            temp.deleteRecursively()
        }
    }
}
