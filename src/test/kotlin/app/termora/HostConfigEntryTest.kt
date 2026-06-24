package app.termora

import org.apache.sshd.client.config.hosts.HostConfigEntry
import kotlin.io.path.createTempFile
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class HostConfigEntryTest {
    @Test
    fun test() {
        val config = createTempFile(prefix = "termora-ssh-config-", suffix = ".config")
        config.writeText(
            """
            Host example
              HostName example.com
              User termora
              Port 2200
            """.trimIndent()
        )

        val entries = HostConfigEntry.readHostConfigEntries(config)

        assertEquals(1, entries.size)
        assertEquals("example", entries.first().host)
        assertEquals("example.com", entries.first().hostName)
        assertEquals("termora", entries.first().username)
        assertEquals(2200, entries.first().port)
    }
}
