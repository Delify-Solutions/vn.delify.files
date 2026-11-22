package vn.delify.files.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import vn.delify.files.desktop.account.AccountController
import java.awt.Dimension

fun main() = application {
    val repository = remember { ConnectionsRepository() }
    val account = remember { AccountController() }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Delify Files",
        state = rememberWindowState(width = 1100.dp, height = 760.dp),
    ) {
        LaunchedEffect(Unit) {
            window.minimumSize = Dimension(820, 560)
        }
        DelifyTheme {
            DelifyApp(repository, account)
        }
    }
}
