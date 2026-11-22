package vn.delify.files.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import vn.delify.files.R
import vn.delify.files.data.Connection
import vn.delify.files.ui.account.AccountScreen
import vn.delify.files.ui.library.LibraryScreen
import vn.delify.files.ui.preview.ImagePreviewScreen
import vn.delify.files.ui.preview.VideoPreviewScreen
import vn.delify.files.ui.remote.ConnectionEditorScreen
import vn.delify.files.ui.remote.ConnectionsScreen
import vn.delify.files.ui.remote.ProviderPickerScreen
import vn.delify.files.ui.remote.RemoteBrowserScreen
import vn.delify.files.ui.settings.SettingsScreen
import vn.delify.files.ui.transfers.TransfersScreen
import kotlinx.coroutines.launch

sealed interface Route {
    data object Files : Route
    data object Connections : Route
    data object ProviderPicker : Route
    data class Editor(val connectionId: String?, val presetId: String? = null) : Route
    data class Remote(val connectionId: String, val prefix: String) : Route
    data object Transfers : Route
    data object Settings : Route
    data object Account : Route
    data class Image(val connectionId: String, val key: String) : Route
    data class Video(val connectionId: String, val key: String) : Route
}

@Composable
fun DelifyFilesApp() {
    val context = LocalContext.current

    val backStack = remember { mutableStateListOf<Route>(Route.Files) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val snackbar: (String) -> Unit = { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    BackHandler(enabled = backStack.size > 1) {
        backStack.removeAt(backStack.lastIndex)
    }

    val route = backStack.last()
    val topLevel = route is Route.Files || route is Route.Connections ||
        route is Route.Transfers || route is Route.Settings

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (topLevel) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(
                        selected = route is Route.Files,
                        onClick = { backStack.clear(); backStack.add(Route.Files) },
                        icon = { Icon(Icons.Filled.FolderOpen, contentDescription = null) },
                        label = { Text(context.getString(R.string.tab_files)) },
                    )
                    NavigationBarItem(
                        selected = route is Route.Connections ||
                            route is Route.Editor || route is Route.Remote ||
                            route is Route.ProviderPicker ||
                            route is Route.Image || route is Route.Video,
                        onClick = { backStack.clear(); backStack.add(Route.Connections) },
                        icon = { Icon(Icons.Filled.Cloud, contentDescription = null) },
                        label = { Text(context.getString(R.string.tab_remote)) },
                    )
                    NavigationBarItem(
                        selected = route is Route.Transfers,
                        onClick = { backStack.clear(); backStack.add(Route.Transfers) },
                        icon = { Icon(Icons.Filled.SwapVert, contentDescription = null) },
                        label = { Text(context.getString(R.string.tab_transfers)) },
                    )
                    NavigationBarItem(
                        selected = route is Route.Settings,
                        onClick = { backStack.clear(); backStack.add(Route.Settings) },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        label = { Text(context.getString(R.string.tab_settings)) },
                    )
                }
            }
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(bottom = padding.calculateBottomPadding())
        ) {
            when (route) {
                is Route.Files -> LibraryScreen(
                    snackbar = snackbar,
                    onPreviewRemote = { connectionId, key, isVideo ->
                        if (isVideo) backStack.add(Route.Video(connectionId, key))
                        else backStack.add(Route.Image(connectionId, key))
                    },
                )

                is Route.Connections -> ConnectionsScreen(
                    onOpen = { conn: Connection -> backStack.add(Route.Remote(conn.id, "")) },
                    onEdit = { conn: Connection? -> backStack.add(Route.Editor(conn?.id, null)) },
                    onAdd = { backStack.add(Route.ProviderPicker) },
                    snackbar = snackbar,
                )

                is Route.ProviderPicker -> ProviderPickerScreen(
                    onBack = { backStack.removeAt(backStack.lastIndex) },
                    onSelect = { preset ->
                        backStack.removeAt(backStack.lastIndex)
                        backStack.add(Route.Editor(null, preset.id))
                    },
                )

                is Route.Editor -> ConnectionEditorScreen(
                    connectionId = route.connectionId,
                    presetId = route.presetId,
                    onBack = { backStack.removeAt(backStack.lastIndex) },
                    onSaved = {
                        backStack.removeAt(backStack.lastIndex)
                    },
                    snackbar = snackbar,
                )

                is Route.Remote -> RemoteBrowserScreen(
                    connectionId = route.connectionId,
                    initialPrefix = route.prefix,
                    onBack = { backStack.removeAt(backStack.lastIndex) },
                    onPreview = { key, isVideo ->
                        if (isVideo) backStack.add(Route.Video(route.connectionId, key))
                        else backStack.add(Route.Image(route.connectionId, key))
                    },
                    snackbar = snackbar,
                )

                is Route.Image -> ImagePreviewScreen(
                    connectionId = route.connectionId,
                    key = route.key,
                    onBack = { backStack.removeAt(backStack.lastIndex) },
                    snackbar = snackbar,
                )

                is Route.Video -> VideoPreviewScreen(
                    connectionId = route.connectionId,
                    key = route.key,
                    onBack = { backStack.removeAt(backStack.lastIndex) },
                )

                is Route.Transfers -> TransfersScreen()

                is Route.Settings -> SettingsScreen(
                    snackbar = snackbar,
                    onOpenAccount = { backStack.add(Route.Account) },
                )

                is Route.Account -> AccountScreen(
                    onBack = { backStack.removeAt(backStack.lastIndex) },
                )
            }
        }
    }

    PassphraseDialog()
}

@Composable
private fun PassphraseDialog() {
    val request = PassphraseGate.request ?: return
    var value by remember(request) { mutableStateOf("") }
    var visible by remember(request) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { PassphraseGate.submit(null) },
        title = { Text("Mã khoá") },
        text = {
            Column {
                Text(
                    "${request.connectionName}\n${request.hint}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    label = { Text("Mã khoá") },
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }) {
                            Icon(
                                if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = null,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { PassphraseGate.submit(value.ifBlank { null }) },
                enabled = value.isNotBlank(),
            ) { Text("Mở khoá") }
        },
        dismissButton = {
            TextButton(onClick = { PassphraseGate.submit(null) }) {
                Text("Huỷ")
            }
        },
    )
}
