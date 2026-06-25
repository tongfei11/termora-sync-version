package app.termora.plugins.sync

import app.termora.AES.CBC.aesCBCDecrypt
import app.termora.AES.CBC.aesCBCEncrypt
import app.termora.AES.decodeBase64
import app.termora.AES.encodeBase64String
import app.termora.Application.ohMyJson
import app.termora.Authentication
import app.termora.Host
import app.termora.LoginScript
import app.termora.Options
import app.termora.Proxy
import app.termora.SerialComm
import app.termora.Tunneling
import app.termora.randomUUID
import app.termora.database.OwnerType
import app.termora.keymgr.OhKeyPair
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal const val TRIMMED_SYNC_SCHEMA = "termora.trimmed-sync.v1"

internal val SUPPORTED_TRIMMED_PROTOCOLS = setOf(
    "SSH",
    "SMB",
    "Local",
    "S3",
    "WebDAV",
    "OSS",
    "COS",
    "OBS",
    "Folder",
)

@Serializable
internal data class TrimmedHostSyncFile(
    val schema: String = TRIMMED_SYNC_SCHEMA,
    val records: List<TrimmedHostRecord>,
)

@Serializable
internal data class TrimmedHostRecord(
    val id: String,
    val protocol: String,
    val name: String,
    val updateDate: Long,
    val payload: String,
)

@Serializable
internal data class TrimmedKeyPairSyncFile(
    val schema: String = TRIMMED_SYNC_SCHEMA,
    val records: List<TrimmedKeyPairRecord>,
)

@Serializable
internal data class TrimmedKeyPairRecord(
    val id: String,
    val name: String,
    val updateDate: Long,
    val payload: String,
)

internal object TrimmedSyncCodec {
    private val hostFields = setOf(
        "id",
        "name",
        "protocol",
        "host",
        "port",
        "username",
        "remark",
        "authentication",
        "proxy",
        "options",
        "tunnelings",
        "sort",
        "parentId",
        "ownerId",
        "creatorId",
        "ownerType",
        "deleted",
        "createDate",
        "updateDate",
        "opaqueFields",
    )

    private val optionFields = setOf(
        "jumpHosts",
        "loginScripts",
        "encoding",
        "env",
        "startupCommand",
        "heartbeatInterval",
        "serialComm",
        "sftpDefaultDirectory",
        "enableX11Forwarding",
        "x11Forwarding",
        "tags",
        "extras",
        "opaqueExtras",
        "opaqueFields",
    )

    private val keyPairFields = setOf(
        "id",
        "publicKey",
        "privateKey",
        "type",
        "name",
        "remark",
        "length",
        "sort",
        "updateDate",
        "opaqueFields",
    )

    fun encodeHostPayload(host: Host, key: ByteArray, iv: ByteArray): String {
        return hostToJson(host).toString().aesCBCEncrypt(key, iv).encodeBase64String()
    }

    fun decodeHostPayload(payload: String, key: ByteArray, iv: ByteArray): Host {
        val text = payload.decodeBase64().aesCBCDecrypt(key, iv).decodeToString()
        return hostFromJson(ohMyJson.parseToJsonElement(text).jsonObject)
    }

    fun encodeKeyPairPayload(keyPair: OhKeyPair, key: ByteArray, iv: ByteArray): String {
        return keyPairToJson(keyPair).toString().aesCBCEncrypt(key, iv).encodeBase64String()
    }

    fun decodeKeyPairPayload(payload: String, key: ByteArray, iv: ByteArray): OhKeyPair {
        val text = payload.decodeBase64().aesCBCDecrypt(key, iv).decodeToString()
        return keyPairFromJson(ohMyJson.parseToJsonElement(text).jsonObject)
    }

    fun hostFromJson(json: JsonObject): Host {
        val optionsJson = json["options"].jsonObjectOrEmpty()
        val extrasJson = optionsJson["extras"].jsonObjectOrEmpty()
        val opaqueHostFields = json["opaqueFields"].jsonObjectOrEmpty().toMutableMap()
        val opaqueOptionFields = optionsJson["opaqueFields"].jsonObjectOrEmpty().toMutableMap()
        val opaqueExtras = optionsJson["opaqueExtras"].jsonObjectOrEmpty().toMutableMap()
        val extras = mutableMapOf<String, String>()

        for ((key, value) in json) {
            if (key !in hostFields) {
                opaqueHostFields.putIfAbsent(key, value)
            }
        }

        for ((key, value) in optionsJson) {
            if (key !in optionFields) {
                opaqueOptionFields.putIfAbsent(key, value)
            }
        }

        for ((key, value) in extrasJson) {
            val primitive = value as? JsonPrimitive
            if (primitive != null && primitive.isString) {
                extras[key] = primitive.content
            } else {
                opaqueExtras.putIfAbsent(key, value)
            }
        }

        return Host(
            id = json["id"].stringValue().orEmpty().ifBlank { randomUUID() },
            name = json["name"].stringValue().orEmpty(),
            protocol = json["protocol"].stringValue().orEmpty(),
            host = json["host"].stringValue().orEmpty(),
            port = json["port"].intValue() ?: 0,
            username = json["username"].stringValue().orEmpty(),
            remark = json["remark"].stringValue().orEmpty(),
            authentication = decodeOrDefault(json["authentication"], Authentication.No),
            proxy = decodeOrDefault(json["proxy"], Proxy.No),
            options = Options(
                jumpHosts = decodeOrDefault(optionsJson["jumpHosts"], emptyList<String>()),
                loginScripts = decodeOrDefault(optionsJson["loginScripts"], emptyList<LoginScript>()),
                encoding = optionsJson["encoding"].stringValue() ?: "UTF-8",
                env = optionsJson["env"].stringValue().orEmpty(),
                startupCommand = optionsJson["startupCommand"].stringValue().orEmpty(),
                heartbeatInterval = optionsJson["heartbeatInterval"].intValue() ?: 30,
                serialComm = decodeOrDefault(optionsJson["serialComm"], SerialComm()),
                sftpDefaultDirectory = optionsJson["sftpDefaultDirectory"].stringValue().orEmpty(),
                enableX11Forwarding = optionsJson["enableX11Forwarding"].booleanValue() ?: false,
                x11Forwarding = optionsJson["x11Forwarding"].stringValue().orEmpty(),
                tags = decodeOrDefault(optionsJson["tags"], emptyList<String>()),
                extras = extras,
                opaqueExtras = opaqueExtras,
                opaqueFields = opaqueOptionFields,
            ),
            opaqueFields = opaqueHostFields,
            tunnelings = decodeOrDefault(json["tunnelings"], emptyList<Tunneling>()),
            sort = json["sort"].longValue() ?: 0L,
            parentId = json["parentId"].stringValue() ?: "0",
            ownerId = json["ownerId"].stringValue() ?: "0",
            creatorId = json["creatorId"].stringValue() ?: "0",
            ownerType = json["ownerType"].stringValue() ?: OwnerType.User.name,
            deleted = json["deleted"].booleanValue() ?: false,
            createDate = json["createDate"].longValue() ?: 0L,
            updateDate = json["updateDate"].longValue() ?: 0L,
        )
    }

    fun hostToJson(host: Host): JsonObject {
        val cleanHost = host.copy(
            options = host.options.copy(opaqueExtras = emptyMap(), opaqueFields = emptyMap()),
            opaqueFields = emptyMap(),
        )
        val hostJson = ohMyJson.encodeToJsonElement<Host>(cleanHost).jsonObject.toMutableMap()
        val optionsJson = hostJson["options"].jsonObjectOrEmpty().toMutableMap()
        val extrasJson = optionsJson["extras"].jsonObjectOrEmpty().toMutableMap()

        for ((key, value) in host.options.opaqueExtras) {
            if (!extrasJson.containsKey(key)) {
                extrasJson[key] = value
            }
        }

        if (extrasJson.isNotEmpty()) {
            optionsJson["extras"] = JsonObject(extrasJson)
        }

        for ((key, value) in host.options.opaqueFields) {
            if (!optionsJson.containsKey(key)) {
                optionsJson[key] = value
            }
        }

        if (optionsJson.isNotEmpty()) {
            hostJson["options"] = JsonObject(optionsJson)
        }

        for ((key, value) in host.opaqueFields) {
            if (!hostJson.containsKey(key)) {
                hostJson[key] = value
            }
        }

        return JsonObject(hostJson)
    }

    fun keyPairFromJson(json: JsonObject): OhKeyPair {
        val opaqueFields = json["opaqueFields"].jsonObjectOrEmpty().toMutableMap()
        for ((key, value) in json) {
            if (key !in keyPairFields) {
                opaqueFields.putIfAbsent(key, value)
            }
        }

        return OhKeyPair(
            id = json["id"].stringValue().orEmpty(),
            publicKey = json["publicKey"].stringValue().orEmpty(),
            privateKey = json["privateKey"].stringValue().orEmpty(),
            type = json["type"].stringValue().orEmpty(),
            name = json["name"].stringValue().orEmpty(),
            remark = json["remark"].stringValue().orEmpty(),
            length = json["length"].intValue() ?: 0,
            sort = json["sort"].longValue() ?: 0L,
            updateDate = json["updateDate"].longValue() ?: System.currentTimeMillis(),
            opaqueFields = opaqueFields,
        )
    }

    fun keyPairToJson(keyPair: OhKeyPair): JsonObject {
        val cleanKeyPair = keyPair.copy(opaqueFields = emptyMap())
        val keyPairJson = ohMyJson.encodeToJsonElement<OhKeyPair>(cleanKeyPair).jsonObject.toMutableMap()
        for ((key, value) in keyPair.opaqueFields) {
            if (!keyPairJson.containsKey(key)) {
                keyPairJson[key] = value
            }
        }
        return JsonObject(keyPairJson)
    }

    private fun JsonElement?.jsonObjectOrEmpty(): JsonObject {
        return runCatching { this?.jsonObject }.getOrNull() ?: JsonObject(emptyMap())
    }

    private fun JsonElement?.stringValue(): String? {
        return (this as? JsonPrimitive)?.contentOrNull
    }

    private fun JsonElement?.intValue(): Int? {
        return (this as? JsonPrimitive)?.intOrNull
    }

    private fun JsonElement?.longValue(): Long? {
        return (this as? JsonPrimitive)?.longOrNull
    }

    private fun JsonElement?.booleanValue(): Boolean? {
        return (this as? JsonPrimitive)?.booleanOrNull
    }

    private inline fun <reified T> decodeOrDefault(element: JsonElement?, defaultValue: T): T {
        if (element == null) return defaultValue
        return runCatching { ohMyJson.decodeFromJsonElement<T>(element) }.getOrDefault(defaultValue)
    }
}
