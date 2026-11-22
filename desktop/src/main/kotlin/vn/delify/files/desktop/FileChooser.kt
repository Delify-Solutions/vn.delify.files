package vn.delify.files.desktop

import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser

/** Native-ish file and folder pickers. macOS uses AWT FileDialog, other platforms use Swing. */
object FileChooser {
    private val isMac: Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("mac")

    fun pickFile(title: String, initialDir: File? = null): File? {
        if (isMac) {
            val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
            initialDir?.takeIf { it.isDirectory }?.let { dialog.directory = it.absolutePath }
            dialog.isVisible = true
            val name = dialog.file ?: return null
            val dir = dialog.directory ?: return null
            return File(dir, name)
        }
        val chooser = JFileChooser().apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.FILES_ONLY
            isMultiSelectionEnabled = false
            initialDir?.takeIf { it.isDirectory }?.let { currentDirectory = it }
        }
        return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile
        } else {
            null
        }
    }

    fun pickDirectory(title: String, initialDir: File? = null): File? {
        if (isMac) {
            val property = "apple.awt.fileDialogForDirectories"
            val previous = System.getProperty(property)
            System.setProperty(property, "true")
            return try {
                val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
                initialDir?.takeIf { it.isDirectory }?.let { dialog.directory = it.absolutePath }
                dialog.isVisible = true
                val name = dialog.file
                val dir = dialog.directory
                when {
                    name != null && dir != null -> File(dir, name)
                    dir != null -> File(dir)
                    else -> null
                }
            } finally {
                if (previous == null) System.clearProperty(property) else System.setProperty(property, previous)
            }
        }
        val chooser = JFileChooser().apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            isMultiSelectionEnabled = false
            initialDir?.takeIf { it.isDirectory }?.let { currentDirectory = it }
        }
        return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile
        } else {
            null
        }
    }
}
