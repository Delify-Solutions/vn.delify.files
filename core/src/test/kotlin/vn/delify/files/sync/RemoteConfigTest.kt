package vn.delify.files.sync

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server's snake_case config keys must map onto the client model. */
class RemoteConfigTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = true }

    @Test
    fun parsesWorkerConfigPayload() {
        val payload = """
            {"config":{
              "ads.home_banner":{"enabled":true,"unitId":"ca-app-pub-1/2","format":"banner","frequency":1},
              "ads.file_list":{"enabled":true,"unitId":"ca-app-pub-3/4","format":"native","every":6},
              "features":{"webApp":false,"sharedFolders":true,"minPremiumDays":90}
            },"version":1}
        """.trimIndent()

        val wrapper = json.decodeFromString(ConfigWrapperForTest.serializer(), payload)
        val config = wrapper.config

        assertTrue(config.homeBanner.enabled)
        assertEquals("ca-app-pub-1/2", config.homeBanner.unitId)
        assertTrue(config.fileList.enabled)
        assertEquals("native", config.fileList.format)
        assertEquals(6, config.fileList.every)
        assertFalse(config.features.webApp)
        assertEquals(90, config.features.minPremiumDays)
    }

    @Test
    fun missingSectionsFallBackToAdsOff() {
        val wrapper = json.decodeFromString(ConfigWrapperForTest.serializer(), """{"config":{},"version":1}""")
        assertFalse(wrapper.config.homeBanner.enabled)
        assertFalse(wrapper.config.fileList.enabled)
        assertTrue(wrapper.config.features.sharedFolders)
    }

    @Test
    fun planPayloadMarksPremiumOnlyWhenServerSaysSo() {
        val premium = json.decodeFromString(
            AccountPlan.serializer(),
            """{"plan":"premium","expiresAt":1790000000000,"quotaBytes":2147483648,"usedBytes":10,
                "capabilities":{"crossDeviceSync":true,"webAccess":true,"sharedFolders":true,"maxDevices":10},
                "upgrade":null}""",
        )
        assertTrue(premium.isPremium)
        assertTrue(premium.capabilities.crossDeviceSync)
        assertEquals(10, premium.capabilities.maxDevices)

        val free = json.decodeFromString(AccountPlan.serializer(), """{"plan":"free"}""")
        assertFalse(free.isPremium)
        assertFalse(free.capabilities.crossDeviceSync)
        assertEquals(2, free.capabilities.maxDevices)
    }
}

/** Mirrors the private wrapper used inside [SyncApiClient]. */
@kotlinx.serialization.Serializable
private data class ConfigWrapperForTest(
    val config: RemoteConfig = RemoteConfig(),
    val version: Int = 1,
)
