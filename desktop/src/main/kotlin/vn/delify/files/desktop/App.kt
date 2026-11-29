package vn.delify.files.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vn.delify.files.desktop.ui.FilesScreen
import vn.delify.files.desktop.ui.ProviderTile
import vn.delify.files.desktop.ui.RemoteBrowserScreen
import vn.delify.files.desktop.ui.StoragesScreen
import vn.delify.files.desktop.ui.AccountScreen
import vn.delify.files.desktop.ui.presetColor
import vn.delify.files.desktop.account.AccountController
import vn.delify.files.desktop.account.AccountUiState
import vn.delify.files.util.formatBytes
import java.io.File

private enum class Section { FILES, STORAGES, ACCOUNT }

@Composable
fun DelifyApp(repository: ConnectionsRepository, account: AccountController) {
    val connections by repository.items.collectAsState()
    val transfer by TransferCenter.state.collectAsState()
    val accountState by account.state.collectAsState()
    var section by remember { mutableStateOf(Section.FILES) }
    var remoteConnectionId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        account.initialize()
    }

    LaunchedEffect(connections) {
        if (remoteConnectionId != null && connections.none { it.connection.id == remoteConnectionId }) {
            remoteConnectionId = null
        }
    }

    Box(Modifier.fillMaxSize()) {
    GlassBackdrop()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 900.dp
        Row(Modifier.fillMaxSize()) {
            Sidebar(
                compact = compact,
                section = section,
                connections = connections,
                account = accountState,
                activeRemoteId = remoteConnectionId,
                onSection = { chosen ->
                    section = chosen
                    remoteConnectionId = null
                },
                onOpenRemote = { remoteConnectionId = it },
                onOpenVault = {
                    val folder = File(accountState.vaultFolder)
                    val error = when {
                        !folder.isDirectory && !folder.mkdirs() ->
                            "Không tạo được thư mục kho ${folder.absolutePath}"
                        !runCatching { java.awt.Desktop.getDesktop().open(folder) }.isSuccess ->
                            "Không mở được thư mục kho bằng ứng dụng hệ thống."
                        else -> null
                    }
                    if (error != null) TransferCenter.notifyError(error) else {
                        TransferCenter.notify("Đã mở ${folder.absolutePath}")
                    }
                },
            )
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val remote = remoteConnectionId?.let { id ->
                        connections.firstOrNull { it.connection.id == id }
                    }
                    when {
                        remote != null -> RemoteBrowserScreen(
                            stored = remote,
                            onBack = { remoteConnectionId = null },
                        )
                        section == Section.FILES -> FilesScreen(
                            connections = connections,
                            onOpenRemote = { remoteConnectionId = it },
                            onAddStorage = { section = Section.STORAGES },
                        )
                        section == Section.STORAGES -> StoragesScreen(
                            connections = connections,
                            repository = repository,
                            onOpenRemote = { remoteConnectionId = it },
                        )
                        else -> AccountScreen(
                            state = accountState,
                            onSetServerUrl = { url -> account.setServerUrl(url) },
                            onLogin = { email, password ->
                                account.signIn(email, password, register = false)
                            },
                            onRegister = { email, password ->
                                account.signIn(email, password, register = true)
                            },
                            onOAuth = { providerId -> account.signInWithOAuth(providerId) },
                            onSetupVault = { passphrase, confirmation ->
                                account.setupVault(passphrase, confirmation)
                            },
                            onUnlock = { passphrase -> account.unlock(passphrase) },
                            onLogout = { account.logout() },
                            onSync = { account.syncNow() },
                            onChooseFolder = {
                                val current = File(accountState.vaultFolder)
                                FileChooser.pickDirectory(
                                    "Chọn thư mục kho",
                                    current.parentFile,
                                )?.let { account.setVaultFolder(it) }
                            },
                            onRefreshProviders = { account.refreshProviders() },
                        )
                    }
                }
                StatusBar(state = transfer)
            }
        }
    }
    }
}

@Composable
private fun Sidebar(
    compact: Boolean,
    section: Section,
    connections: List<StoredConnection>,
    account: AccountUiState,
    activeRemoteId: String?,
    onSection: (Section) -> Unit,
    onOpenRemote: (String) -> Unit,
    onOpenVault: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = if (GlassStyle.enabled) 0.52f else 1f),
        modifier = Modifier
            .width(if (compact) 76.dp else 230.dp)
            .fillMaxHeight()
            .border(
                width = 1.dp,
                color = if (GlassStyle.enabled) Color.White.copy(alpha = 0.07f) else MaterialTheme.colorScheme.outlineVariant,
            ),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.Cloud,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                if (!compact) {
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            "DeFiles",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                        Text(
                            "delify.vn",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            if (!compact) {
                Text(
                    "DUYỆT",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            SidebarItem(
                icon = Icons.Outlined.Folder,
                label = "Tệp",
                selected = section == Section.FILES && activeRemoteId == null,
                compact = compact,
                onClick = { onSection(Section.FILES) },
            )
            SidebarItem(
                icon = Icons.Outlined.Cloud,
                label = "Kho lưu trữ",
                selected = section == Section.STORAGES && activeRemoteId == null,
                compact = compact,
                onClick = { onSection(Section.STORAGES) },
            )
            SidebarItem(
                icon = Icons.Outlined.Person,
                label = "Tài khoản",
                selected = section == Section.ACCOUNT && activeRemoteId == null,
                compact = compact,
                onClick = { onSection(Section.ACCOUNT) },
            )
            if (!compact) {
                Spacer(Modifier.height(14.dp))
                Text(
                    "KHO CÁ NHÂN",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            SidebarItem(
                icon = Icons.Outlined.FolderShared,
                label = File(account.vaultFolder).name.ifBlank { "Kho DeFiles" },
                selected = false,
                compact = compact,
                onClick = onOpenVault,
            )

            val openable = connections.filter { RemoteSupport.isSupported(it.connection.type) }
            if (!compact && openable.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text(
                    "KHO ĐÃ LƯU",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
                openable.take(6).forEach { stored ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                if (stored.connection.id == activeRemoteId) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.13f)
                                } else {
                                    androidx.compose.ui.graphics.Color.Transparent
                                },
                            )
                            .clickable { onOpenRemote(stored.connection.id) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        ProviderTile(
                            presetId = stored.presetId,
                            fallbackText = stored.connection.name.take(2).uppercase(),
                            colorArgb = presetColor(stored.presetId),
                            modifier = Modifier.size(24.dp),
                            corner = 7.dp,
                        )
                        Spacer(Modifier.width(9.dp))
                        Text(
                            stored.connection.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (openable.size > 6) {
                    Text(
                        "+${openable.size - 6} kho khác",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 10.dp, top = 4.dp),
                    )
                }
            }

            Spacer(Modifier.weight(1f))
            if (!compact) {
                Text(
                    "Bản desktop · Compose",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun SidebarItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val background = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else androidx.compose.ui.graphics.Color.Transparent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (compact) Arrangement.Center else Arrangement.Start,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 0.dp else 10.dp, vertical = 10.dp),
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(21.dp),
        )
        if (!compact) {
            Spacer(Modifier.width(11.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun StatusBar(state: TransferState) {
    val fraction = if (state.total > 0) (state.processed.toFloat() / state.total).coerceIn(0f, 1f) else -1f
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column {
            if (state.busy && fraction >= 0f) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    state.busy -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    state.isError -> Icon(
                        Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                    state.message != null -> Icon(
                        Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    else -> Icon(
                        Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = when {
                        state.message != null && state.title != null -> "${state.title} · ${state.message}"
                        state.message != null -> state.message!!
                        else -> "Sẵn sàng"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    color = when {
                        state.isError -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (state.busy && fraction >= 0f) {
                    Text(
                        "${(fraction * 100).toInt()}% · ${formatBytes(state.processed)} / ${formatBytes(state.total)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
