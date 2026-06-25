package app.termora.plugins.sync

import app.termora.Authentication
import app.termora.AuthenticationType
import app.termora.Host
import app.termora.Options
import app.termora.Proxy
import app.termora.ProxyType
import app.termora.Tunneling
import app.termora.TunnelingType
import app.termora.keymgr.OhKeyPair
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrimmedSyncCodecTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `captures unknown host fields and structured extras`() {
        val host = TrimmedSyncCodec.hostFromJson(
            json.parseToJsonElement(
                """
                {
                  "id": "ssh-host",
                  "name": "SSH Host",
                  "protocol": "SSH",
                  "host": "example.com",
                  "port": 22,
                  "username": "root",
                  "authentication": { "type": "Password", "password": "secret" },
                  "options": {
                    "jumpHosts": ["jump-1"],
                    "startupCommand": "echo ready",
                    "extras": {
                      "forwardAgent": "true",
                      "haven.authMethods": ["publickey", "password"],
                      "haven.tunnelOnly": true
                    },
                    "haven.locality": { "platform": "android" }
                  },
                  "tunnelings": [
                    {
                      "name": "db",
                      "type": "Local",
                      "sourceHost": "127.0.0.1",
                      "sourcePort": 15432,
                      "destinationHost": "db.internal",
                      "destinationPort": 5432
                    }
                  ],
                  "haven.connectionProfile.trimmed.v1": { "platform": "android" }
                }
                """.trimIndent()
            ).jsonObject
        )

        assertEquals(listOf("jump-1"), host.options.jumpHosts)
        assertEquals("true", host.options.extras["forwardAgent"])
        assertEquals(
            listOf("publickey", "password"),
            host.options.opaqueExtras.getValue("haven.authMethods").jsonObjectOrArrayValues()
        )
        assertTrue(host.options.opaqueExtras.containsKey("haven.tunnelOnly"))
        assertEquals(
            "android",
            host.options.opaqueFields.getValue("haven.locality").jsonObject.getValue("platform").jsonPrimitive.content
        )
        assertEquals(
            "android",
            host.opaqueFields.getValue("haven.connectionProfile.trimmed.v1").jsonObject.getValue("platform").jsonPrimitive.content
        )
        assertEquals(1, host.tunnelings.size)
        assertEquals("db", host.tunnelings.first().name)
    }

    @Test
    fun `host round trip preserves trimmed shadow and protocol fields`() {
        val original = Host(
            id = "mixed-host",
            name = "Original",
            protocol = "SMB",
            host = "files.internal",
            port = 445,
            username = "alice",
            authentication = Authentication(AuthenticationType.Password, "pw"),
            proxy = Proxy(ProxyType.HTTP, "proxy.internal", 8080, username = "u", password = "p"),
            options = Options(
                jumpHosts = listOf("jump-a"),
                startupCommand = "echo smb",
                env = "LANG=en_US.UTF-8",
                encoding = "UTF-8",
                extras = mapOf(
                    "smb.share" to "team-share",
                    "smb.domain" to "CORP",
                    "oss.delimiter" to "/"
                ),
                opaqueExtras = mapOf(
                    "haven.disabledTunnelings" to json.parseToJsonElement("""[{"name":"old"}]""")
                ),
                opaqueFields = mapOf(
                    "haven.cloudRawConfig" to json.parseToJsonElement("""{"provider":"obs"}""")
                )
            ),
            opaqueFields = mapOf(
                "haven.related.trimmed.v1" to json.parseToJsonElement("""{"group":"ops"}""")
            ),
            tunnelings = listOf(
                Tunneling(
                    name = "socks",
                    type = TunnelingType.Dynamic,
                    sourceHost = "127.0.0.1",
                    sourcePort = 1080,
                )
            ),
            updateDate = 42L,
        )

        val edited = original.copy(name = "Edited", remark = "updated")
        val roundTripped = TrimmedSyncCodec.hostFromJson(TrimmedSyncCodec.hostToJson(edited))

        assertEquals("Edited", roundTripped.name)
        assertEquals("updated", roundTripped.remark)
        assertEquals(listOf("team-share", "CORP", "/"), listOf(
            roundTripped.options.extras["smb.share"],
            roundTripped.options.extras["smb.domain"],
            roundTripped.options.extras["oss.delimiter"],
        ))
        assertEquals(listOf("jump-a"), roundTripped.options.jumpHosts)
        assertEquals(
            "ops",
            roundTripped.opaqueFields.getValue("haven.related.trimmed.v1").jsonObject.getValue("group").jsonPrimitive.content
        )
        assertTrue(roundTripped.options.opaqueExtras.containsKey("haven.disabledTunnelings"))
        assertEquals(
            "obs",
            roundTripped.options.opaqueFields.getValue("haven.cloudRawConfig").jsonObject.getValue("provider").jsonPrimitive.content
        )
        assertEquals(TunnelingType.Dynamic, roundTripped.tunnelings.first().type)
    }

    @Test
    fun `trimmed sample file round trips supported protocols`() {
        val key = "trimmed-sync-key".padEnd(16, '0').toByteArray()
        val hosts = listOf(
            Host(id = "ssh-1", name = "SSH", protocol = "SSH", host = "ssh.internal", port = 22, username = "root"),
            Host(
                id = "local-1",
                name = "Local",
                protocol = "Local",
                options = Options(env = "A=1", startupCommand = "pwd", encoding = "UTF-8")
            ),
            Host(
                id = "s3-1",
                name = "S3",
                protocol = "S3",
                host = "s3.internal",
                options = Options(extras = mapOf("s3.region" to "cn-hz", "s3.delimiter" to "/"))
            ),
            Host(
                id = "webdav-1",
                name = "WebDAV",
                protocol = "WebDAV",
                host = "https://dav.internal",
                username = "dav"
            ),
            Host(id = "folder-1", name = "Folder", protocol = "Folder"),
            Host(
                id = "obs-1",
                name = "OBS",
                protocol = "OBS",
                options = Options(extras = mapOf("oss.delimiter" to "/"))
            )
        )

        val sampleFile = TrimmedHostSyncFile(
            records = hosts.map { host ->
                TrimmedHostRecord(
                    id = host.id,
                    protocol = host.protocol,
                    name = host.name,
                    updateDate = host.updateDate,
                    payload = TrimmedSyncCodec.encodeHostPayload(host, key, iv(host.id)),
                )
            }
        )

        val decoded = json.decodeFromString<TrimmedHostSyncFile>(json.encodeToString(sampleFile))
            .records
            .map { record -> TrimmedSyncCodec.decodeHostPayload(record.payload, key, iv(record.id)) }

        assertEquals(listOf("SSH", "Local", "S3", "WebDAV", "Folder", "OBS"), decoded.map { it.protocol })
        assertEquals("A=1", decoded.first { it.protocol == "Local" }.options.env)
        assertEquals("/", decoded.first { it.protocol == "S3" }.options.extras["s3.delimiter"])
        assertEquals("/", decoded.first { it.protocol == "OBS" }.options.extras["oss.delimiter"])
        assertTrue(SUPPORTED_TRIMMED_PROTOCOLS.contains("Folder"))
        assertFalse(SUPPORTED_TRIMMED_PROTOCOLS.contains("VNC"))
    }

    @Test
    fun `key pair round trip preserves haven shadow fields`() {
        val keyPair = TrimmedSyncCodec.keyPairFromJson(
            json.parseToJsonElement(
                """
                {
                  "id": "key-1",
                  "name": "deploy",
                  "type": "ED25519",
                  "publicKey": "pub",
                  "privateKey": "pri",
                  "length": 256,
                  "sort": 10,
                  "haven.key.certificateBytes": "cert-data",
                  "haven.key.biometricProtected": true
                }
                """.trimIndent()
            ).jsonObject
        )

        val roundTripped = TrimmedSyncCodec.keyPairFromJson(TrimmedSyncCodec.keyPairToJson(keyPair))

        assertEquals("deploy", roundTripped.name)
        assertEquals(
            "cert-data",
            roundTripped.opaqueFields.getValue("haven.key.certificateBytes").jsonPrimitive.content
        )
        assertTrue(roundTripped.opaqueFields.containsKey("haven.key.biometricProtected"))
    }

    @Test
    fun `git syncer writes tags content instead of host content`() {
        val syncer = object : GitSyncer() {
            override fun newPullRequestBuilder(config: SyncConfig): Request.Builder {
                return Request.Builder().url("https://example.com/pull")
            }

            override fun newPushRequestBuilder(gistFiles: List<GistFile>, config: SyncConfig): Request.Builder {
                return Request.Builder().url("https://example.com/push")
            }

            override fun encodeHostsContent(key: ByteArray): String = "hosts-payload"
            override fun encodeTagsContent(key: ByteArray): String = "tags-payload"
        }

        val files = syncer.buildGistFiles(
            SyncConfig(
                type = SyncType.GitHub,
                token = "token",
                gistId = "gist",
                options = emptyMap(),
                ranges = setOf(SyncRange.Hosts),
            )
        )

        assertEquals("hosts-payload", files.first { it.filename == "Hosts" }.content)
        assertEquals("tags-payload", files.first { it.filename == "Tags" }.content)
    }

    private fun iv(id: String): ByteArray {
        return id.padEnd(16, '0').toByteArray().copyOfRange(0, 16)
    }

    private fun JsonElement.jsonObjectOrArrayValues(): List<String> {
        return jsonArray.map { it.jsonPrimitive.content }
    }
}
