package vn.delify.files.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import vn.delify.files.data.ProviderType
import vn.delify.files.desktop.liquidGlass
import vn.delify.files.desktop.StoredConnection

/**
 * The Files tab is the drive list: every storage the user connected is a drive whose
 * contents live at the provider (S3, WebDAV, Telegram Saved Messages). Files on this
 * machine are only touched when the user explicitly picks one to upload.
 */
@Composable
fun FilesScreen(
    connections: List<StoredConnection>,
    onOpenRemote: (String) -> Unit,
    onAddStorage: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, top = 22.dp)) {
        Text("Ổ của tôi", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(2.dp))
        Text(
            "Mỗi kho là một ổ riêng: tệp nằm tại nhà cung cấp, mở ổ nào thì duyệt kho đó.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(18.dp))

        if (connections.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Surface(
                    color = Color.Transparent,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.width(520.dp).liquidGlass(18.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(30.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Icon(
                                Icons.Outlined.Cloud,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(14.dp).size(30.dp),
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text("Chưa có ổ nào", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Thêm Amazon S3, Cloudflare R2, WebDAV hoặc Telegram để bắt đầu. Tệp sẽ nằm trên kho đó, không phải trên máy này.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = onAddStorage) { Text("Thêm kho lưu trữ") }
                    }
                }
            }
            return@Column
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 20.dp),
        ) {
            items(connections.sortedBy { it.connection.name.lowercase() }, key = { it.connection.id }) { stored ->
                DriveCard(stored = stored, onOpen = { onOpenRemote(stored.connection.id) })
            }
        }
    }
}

@Composable
private fun DriveCard(stored: StoredConnection, onOpen: () -> Unit) {
    val connection = stored.connection
    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().liquidGlass(14.dp),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            ProviderTile(
                presetId = stored.presetId,
                fallbackText = connection.name.take(2).uppercase(),
                colorArgb = presetColor(stored.presetId),
                modifier = Modifier.size(46.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        connection.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(8.dp))
                    TypeBadge(connection.type)
                    if (connection.encryptUploads) {
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            "Mã hoá",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    when (connection.type) {
                        ProviderType.S3 -> listOf(connection.bucket, connection.endpoint)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                            .ifBlank { "S3" }

                        ProviderType.WEBDAV -> connection.endpoint.ifBlank { "WebDAV" }
                        ProviderType.TELEGRAM -> "Telegram Saved Messages"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            Button(onClick = onOpen) {
                Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Mở")
            }
        }
    }
}
