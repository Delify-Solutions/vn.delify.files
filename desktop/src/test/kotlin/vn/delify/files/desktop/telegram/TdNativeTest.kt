package vn.delify.files.desktop.telegram

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proves the bundled TDLib loads with its OpenSSL dependencies and answers a clientless
 * request. Network and login are out of scope here.
 */
class TdNativeTest {
    @Test
    fun loadsTdlibAndReportsVersion() {
        val response = TdNative.execute("""{"@type":"getOption","name":"version"}""")
        assertTrue("unexpected response: $response", response?.contains("1.8") == true)
    }
}
