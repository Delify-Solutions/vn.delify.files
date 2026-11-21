package vn.delify.files

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import vn.delify.files.data.ConnectionStore
import vn.delify.files.tg.TdClient
import vn.delify.files.ui.DelifyFilesApp
import vn.delify.files.ui.theme.DelifyFilesTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ConnectionStore.init(this)
        TdClient.init(this)
        setContent {
            DelifyFilesTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    DelifyFilesApp()
                }
            }
        }
    }
}
