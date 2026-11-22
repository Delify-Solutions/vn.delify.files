package vn.delify.files.desktop.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.delify.files.desktop.DelifyTheme
import vn.delify.files.desktop.ImageLoader
import vn.delify.files.desktop.account.AccountUiState
import vn.delify.files.desktop.account.VaultStatus
import vn.delify.files.sync.ProviderInfo
import vn.delify.files.sync.SyncUser
import java.io.File

/**
 * Renders the real account screen offscreen into /tmp so the verification screenshots
 * can be regenerated without a window server. Uses the same composable as the app.
 */
class AccountScreenshotsTest {
    private val providers = listOf(
        ProviderInfo(id = "google", displayName = "Google", clientId = "client-id"),
        ProviderInfo(id = "microsoft", displayName = "Microsoft", clientId = "client-id"),
        ProviderInfo(id = "discord", displayName = "Discord", clientId = "client-id"),
        ProviderInfo(id = "telegram", displayName = "Telegram", clientId = "client-id"),
    )

    @Test
    fun rendersLoginAndSyncReadyScreenshots() {
        render(
            state = AccountUiState(
                baseUrl = "http://127.0.0.1:8787",
                vaultFolder = File(System.getProperty("user.home"), "Delify Files").absolutePath,
                providers = providers,
                providersLoaded = true,
            ),
            target = screenshotTarget("desktop_account_login.png"),
        )
        render(
            state = AccountUiState(
                baseUrl = "http://127.0.0.1:8787",
                vaultFolder = File(System.getProperty("user.home"), "Delify Files").absolutePath,
                providers = providers,
                providersLoaded = true,
                user = SyncUser(
                    id = "user-1",
                    email = "login@example.com",
                    displayName = "Delify User",
                ),
                vault = VaultStatus.LOCKED,
                needsSetup = true,
            ),
            target = screenshotTarget("desktop_account_vault.png"),
        )
        render(
            state = AccountUiState(
                baseUrl = "http://127.0.0.1:8787",
                vaultFolder = File(System.getProperty("user.home"), "Delify Files").absolutePath,
                providers = providers,
                providersLoaded = true,
                user = SyncUser(
                    id = "user-1",
                    email = "login@example.com",
                    displayName = "Delify User",
                ),
                vault = VaultStatus.UNLOCKED,
                revision = 12,
                quotaBytes = 2L * 1024 * 1024 * 1024,
                usedBytes = 24L * 1024 * 1024,
                lastSyncAt = 1_763_800_000_000L,
                status = "Đồng bộ hoàn tất: tải lên 1 tệp.",
            ),
            target = screenshotTarget("desktop_account_sync.png"),
        )
    }

    private fun screenshotTarget(name: String): File {
        val tmp = File("/tmp")
        return if (tmp.isDirectory) File(tmp, name) else File(System.getProperty("java.io.tmpdir"), name)
    }

    @Test
    fun providerLogosAreBundled() {
        listOf("google", "microsoft", "discord", "telegram").forEach { id ->
            assertNotNull("missing brand logo for $id", ImageLoader.logo(id))
        }
    }

    private fun render(state: AccountUiState, target: File) {
        val scene = ImageComposeScene(
            width = 1000,
            height = 840,
            density = Density(1f),
        ) {
            DelifyTheme {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    AccountScreen(
                        state = state,
                        onSetServerUrl = { true },
                        onLogin = { _, _ -> },
                        onRegister = { _, _ -> },
                        onOAuth = { _ -> },
                        onSetupVault = { _, _ -> },
                        onUnlock = { _ -> },
                        onLogout = {},
                        onSync = {},
                        onChooseFolder = {},
                        onRefreshProviders = {},
                    )
                }
            }
        }
        try {
            val image = scene.render()
            val data = image.encodeToData(EncodedImageFormat.PNG)
                ?: error("cannot encode screenshot")
            target.writeBytes(data.bytes)
            assertTrue("screenshot must not be empty", target.length() > 2000)
        } finally {
            scene.close()
        }
    }
}
