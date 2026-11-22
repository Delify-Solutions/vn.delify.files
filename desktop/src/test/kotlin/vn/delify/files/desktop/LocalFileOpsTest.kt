package vn.delify.files.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalFileOpsTest {
    @Test
    fun zipAndUnzipRoundTrip() {
        val root = kotlin.io.path.createTempDirectory("delify-zip").toFile()
        try {
            val source = File(root, "photos").apply { mkdirs() }
            File(source, "a.txt").writeText("hello")
            File(source, "nested").mkdirs()
            File(source, "nested/b.txt").writeText("world")

            val archive = LocalFileOps.zip(source) { }
            assertTrue(archive.isFile)
            assertEquals("photos.zip", archive.name)

            val restoredRoot = File(root, "extracted").apply { mkdirs() }
            val archiveCopy = File(restoredRoot, archive.name).apply { archive.copyTo(this) }
            val restored = LocalFileOps.unzip(archiveCopy) { }
            assertEquals("hello", File(restored, "photos/a.txt").readText())
            assertEquals("world", File(restored, "photos/nested/b.txt").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun uniqueNamesDoNotOverwrite() {
        val root = kotlin.io.path.createTempDirectory("delify-names").toFile()
        try {
            File(root, "report.pdf").writeText("one")
            val second = RemoteSupport.uniqueFile(root, "report.pdf")
            assertEquals("report (1).pdf", second.name)

            File(root, "backup").mkdirs()
            val secondDir = RemoteSupport.uniqueDir(root, "backup")
            assertEquals("backup (1)", secondDir.name)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun zipSlipEntriesAreRejected() {
        val root = kotlin.io.path.createTempDirectory("delify-slip").toFile()
        try {
            val archive = File(root, "evil.zip")
            java.util.zip.ZipOutputStream(archive.outputStream()).use { out ->
                out.putNextEntry(java.util.zip.ZipEntry("../escape.txt"))
                out.write("bad".toByteArray())
                out.closeEntry()
            }
            var failed = false
            try {
                LocalFileOps.unzip(archive) { }
            } catch (_: java.io.IOException) {
                failed = true
            }
            assertTrue("zip slip must be rejected", failed)
            assertTrue(!File(root.parentFile, "escape.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
