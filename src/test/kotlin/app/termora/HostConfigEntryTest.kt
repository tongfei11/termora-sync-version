package app.termora

import org.apache.sshd.client.config.hosts.HostConfigEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.io.path.createTempFile
import kotlin.io.path.writeText

class HostConfigEntryTest {
    @Test
    fun `reads host entries from an explicit config file`() {
        val config = createTempFile("termora-ssh-config").apply {
            writeText(
                """
                Host example
                    HostName example.com
                    User deploy
                    Port 2222
                """.trimIndent()
            )
            toFile().deleteOnExit()
        }

        val entries = HostConfigEntry.readHostConfigEntries(config)

        assertEquals(1, entries.size)
        assertEquals("example", entries.single().host)
        assertEquals("example.com", entries.single().hostName)
        assertEquals("deploy", entries.single().username)
        assertEquals(2222, entries.single().port)
    }
}
