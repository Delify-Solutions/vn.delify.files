package vn.delify.files.ui.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import vn.delify.files.crypto.EncFile
import vn.delify.files.crypto.KeyVault
import vn.delify.files.data.Connection
import vn.delify.files.data.ConnectionStore
import vn.delify.files.data.remote.RemoteClient
import vn.delify.files.data.remote.RemoteFactory
import vn.delify.files.ui.PassphraseGate
import vn.delify.files.ui.theme.AppBackground
import vn.delify.files.util.humanizeError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

private const val MAX_PREVIEW_DIMENSION = 2048

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImagePreviewScreen(
    connectionId: String,
    key: String,
    onBack: () -> Unit,
    snackbar: (String) -> Unit,
) {
    val conn = ConnectionStore.get(connectionId) ?: return
    val client = remember(conn.id) { RemoteFactory.create(conn) }
    DisposableEffect(client) {
        onDispose { client.close() }
    }

    val currentSnackbar by rememberUpdatedState(snackbar)
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(conn.id, key) {
        loading = true
        error = null
        try {
            val passphrase = resolvePassphrase(conn, client, key, currentSnackbar)
            if (EncFile.isEncrypted(key) && passphrase == null) {
                onBack()
                return@LaunchedEffect
            }
            val decoded = withContext(Dispatchers.IO) {
                val bytes = if (EncFile.isEncrypted(key)) {
                    EncFile.decryptToBytes(client, key, passphrase!!)
                } else {
                    val size = client.head(key)
                    if (size <= 0) ByteArray(0) else client.getRange(key, 0, size - 1)
                }
                if (bytes.isEmpty()) {
                    throw IOException("Không đọc được ảnh")
                }
                decodeSampled(bytes) ?: throw IOException("Không giải mã được ảnh")
            }
            bitmap = decoded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = humanizeError(e)
        } finally {
            loading = false
        }
    }

    Scaffold(
        containerColor = AppBackground,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        EncFile.displayName(key),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AppBackground),
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(AppBackground),
            contentAlignment = Alignment.Center,
        ) {
            val current = bitmap
            when {
                current != null -> Image(
                    bitmap = current.asImageBitmap(),
                    contentDescription = EncFile.displayName(key),
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )

                loading -> CircularProgressIndicator()

                error != null -> Text(
                    text = error!!,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoPreviewScreen(
    connectionId: String,
    key: String,
    onBack: () -> Unit,
) {
    val conn = ConnectionStore.get(connectionId) ?: return
    val client = remember(conn.id) { RemoteFactory.create(conn) }
    DisposableEffect(client) {
        onDispose { client.close() }
    }

    var passphrase by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(conn.id, key) {
        if (EncFile.isEncrypted(key)) {
            val pass = KeyVault.get(conn.id)
                ?: PassphraseGate.ask(conn.name)?.also { if (it.isNotBlank()) KeyVault.put(conn.id, it) }
            if (pass == null) {
                onBack()
                return@LaunchedEffect
            }
            val ok = try {
                withContext(Dispatchers.IO) { EncFile.checkPassphrase(client, key, pass) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                return@LaunchedEffect
            }
            if (!ok) {
                KeyVault.clear(conn.id)
                onBack()
                return@LaunchedEffect
            }
            passphrase = pass
        }
        ready = true
    }

    Scaffold(
        containerColor = AppBackground,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        EncFile.displayName(key),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AppBackground),
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(AppBackground),
            contentAlignment = Alignment.Center,
        ) {
            when {
                failed -> Text(
                    text = "Không phát được video",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(24.dp),
                )

                ready -> RemoteVideoPlayer(
                    client = client,
                    key = key,
                    passphrase = passphrase,
                    onError = { failed = true },
                    modifier = Modifier.fillMaxSize(),
                )

                else -> CircularProgressIndicator()
            }
        }
    }
}

@Composable
private fun RemoteVideoPlayer(
    client: RemoteClient,
    key: String,
    passphrase: String?,
    onError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val latestOnError by rememberUpdatedState(onError)

    val player = remember(client, key, passphrase) {
        ExoPlayer.Builder(context).build().apply {
            val factory = ProgressiveMediaSource.Factory(
                RemoteMediaDataSourceFactory(client, key, passphrase),
            )
            setMediaSource(factory.createMediaSource(MediaItem.fromUri("zipfiles://remote")))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(player, view) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                latestOnError()
            }
        }
        player.addListener(listener)
        val wasKeepScreenOn = view.keepScreenOn
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = wasKeepScreenOn
            player.removeListener(listener)
            player.release()
        }
    }

    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.setPlayer(player)
                useController = true
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            }
        },
        update = { it.setPlayer(player) },
        modifier = modifier,
    )
}

/** Returns the unlocked passphrase, or null when the key is plain or the user cancelled. */
private suspend fun resolvePassphrase(
    conn: Connection,
    client: RemoteClient,
    key: String,
    snackbar: (String) -> Unit,
): String? {
    if (!EncFile.isEncrypted(key)) return null
    val pass = KeyVault.get(conn.id)
        ?: PassphraseGate.ask(conn.name)?.also { if (it.isNotBlank()) KeyVault.put(conn.id, it) }
        ?: return null
    val ok = withContext(Dispatchers.IO) { EncFile.checkPassphrase(client, key, pass) }
    if (!ok) {
        KeyVault.clear(conn.id)
        snackbar("Sai mã khoá")
        return null
    }
    return pass
}

private fun decodeSampled(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > MAX_PREVIEW_DIMENSION ||
        bounds.outHeight / sample > MAX_PREVIEW_DIMENSION
    ) {
        sample *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}
