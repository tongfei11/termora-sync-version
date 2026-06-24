package app.termora.plugins.sync

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class OneDriveSyncerTest {

    @Test
    fun `uses sync json in OneDrive app folder by default`() {
        val config = config(filePath = "")

        assertEquals(OneDriveSyncer.DEFAULT_FILE_NAME, OneDriveSyncer.getFilePath(config))
        assertEquals(
            "https://graph.microsoft.com/v1.0/me/drive/special/approot",
            OneDriveSyncer.getAppRootUrl()
        )
        assertEquals(
            "https://graph.microsoft.com/v1.0/me/drive/items/approot-id:/sync.json:/content",
            OneDriveSyncer.getContentUrl("approot-id", config)
        )
    }

    @Test
    fun `encodes each OneDrive path segment`() {
        val config = config(filePath = "Termora Sync/配置.json")

        assertEquals(
            "https://graph.microsoft.com/v1.0/me/drive/items/approot-id:/Termora%20Sync/%E9%85%8D%E7%BD%AE.json:/content",
            OneDriveSyncer.getContentUrl("approot-id", config)
        )
    }

    @Test
    fun `encryption key does not depend on Microsoft access token`() {
        val first = OneDriveSyncer.deriveKey("passphrase", "sync.json")
        val second = OneDriveSyncer.deriveKey("passphrase", "sync.json")
        val different = OneDriveSyncer.deriveKey("different", "sync.json")

        assertContentEquals(first, second)
        assertFalse(first.contentEquals(different))
    }

    private fun config(filePath: String): SyncConfig {
        return SyncConfig(
            type = SyncType.OneDrive,
            token = "access-token",
            gistId = "passphrase",
            options = mapOf("domain" to filePath),
        )
    }
}
