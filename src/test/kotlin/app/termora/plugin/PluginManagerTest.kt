package app.termora.plugin

import kotlin.test.Test
import kotlin.test.assertEquals

class PluginManagerTest {
    @Test
    fun `loads only MVP internal plugins`() {
        val pluginNames = PluginManager.getInstance()
            .getLoadedPluginDescriptor()
            .filter { it.origin == PluginOrigin.Internal }
            .map { it.plugin.getName() }
            .toSet()

        assertEquals(
            setOf(
                "Dynamic Extension",
                "Badge",
                "Frame",
                "SSH Protocol",
                "SFTP Pty Protocol",
                "Local Transfer",
            ),
            pluginNames,
        )
    }
}
