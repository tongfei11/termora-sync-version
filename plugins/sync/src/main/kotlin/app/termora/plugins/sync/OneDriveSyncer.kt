package app.termora.plugins.sync

import app.termora.Application.ohMyJson
import app.termora.ApplicationScope
import app.termora.DeletedData
import app.termora.ResponseException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.commons.io.IOUtils
import org.slf4j.LoggerFactory
import java.net.URLEncoder

class OneDriveSyncer private constructor() : SafetySyncer() {
    companion object {
        const val DEFAULT_FILE_NAME = "sync.json"
        private val log = LoggerFactory.getLogger(OneDriveSyncer::class.java)

        fun getInstance(): OneDriveSyncer {
            return ApplicationScope.forApplicationScope().getOrCreate(OneDriveSyncer::class) { OneDriveSyncer() }
        }

        internal fun getFilePath(config: SyncConfig): String {
            return config.options["domain"]?.trim()?.trim('/')?.takeIf { it.isNotBlank() } ?: DEFAULT_FILE_NAME
        }

        internal fun getAppRootUrl(): String {
            return "https://graph.microsoft.com/v1.0/me/drive/special/approot"
        }

        internal fun getContentUrl(appRootId: String, config: SyncConfig): String {
            val path = getFilePath(config)
                .split('/')
                .filter { it.isNotBlank() }
                .joinToString("/") { encodePathSegment(it) }
            return "https://graph.microsoft.com/v1.0/me/drive/items/$appRootId:/$path:/content"
        }

        internal fun deriveKey(passphrase: String, filePath: String): ByteArray {
            return PBKDF2.generateSecret(
                passphrase.toCharArray(),
                filePath.toByteArray(),
                10000, 128
            )
        }

        private fun encodePathSegment(segment: String): String {
            return URLEncoder.encode(segment, Charsets.UTF_8).replace("+", "%20")
        }
    }

    override fun pull(config: SyncConfig): GistResponse {
        val response = httpClient.newCall(newRequestBuilder(config).get().build()).execute()
        if (response.isSuccessful.not()) {
            if (response.code == 404) {
                IOUtils.closeQuietly(response)
                return GistResponse(config, emptyList())
            }
            throw responseException(response)
        }

        val text = response.use { resp -> resp.body.use { it.string() } }

        if (text.isBlank()) {
            return GistResponse(config, emptyList())
        }

        val json = ohMyJson.decodeFromString<JsonObject>(text)
        val deletedData = mutableListOf<DeletedData>()
        json["DeletedData"]?.jsonPrimitive?.content?.let { deletedData.addAll(decodeDeletedData(it, config)) }

        if (config.ranges.contains(SyncRange.Hosts)) {
            json["Tags"]?.jsonPrimitive?.content?.let {
                decodeTags(it, deletedData.filter { e -> e.type == "Tag" }, config)
            }
            json["Hosts"]?.jsonPrimitive?.content?.let {
                decodeHosts(it, deletedData.filter { e -> e.type == "Host" }, config)
            }
        }

        if (config.ranges.contains(SyncRange.KeyPairs)) {
            json["KeyPairs"]?.jsonPrimitive?.content?.let {
                decodeKeys(it, deletedData.filter { e -> e.type == "KeyPair" }, config)
            }
        }

        if (config.ranges.contains(SyncRange.KeywordHighlights)) {
            json["KeywordHighlights"]?.jsonPrimitive?.content?.let {
                decodeKeywordHighlights(it, deletedData.filter { e -> e.type == "KeywordHighlight" }, config)
            }
        }

        if (config.ranges.contains(SyncRange.Macros)) {
            json["Macros"]?.jsonPrimitive?.content?.let {
                decodeMacros(it, deletedData.filter { e -> e.type == "Macro" }, config)
            }
        }

        if (config.ranges.contains(SyncRange.Keymap)) {
            json["Keymaps"]?.jsonPrimitive?.content?.let {
                decodeKeymaps(it, deletedData.filter { e -> e.type == "Keymap" }, config)
            }
        }

        if (config.ranges.contains(SyncRange.Snippets)) {
            json["Snippets"]?.jsonPrimitive?.content?.let {
                decodeSnippets(it, deletedData.filter { e -> e.type == "Snippet" }, config)
            }
        }

        return GistResponse(config, emptyList())
    }

    override fun push(config: SyncConfig): GistResponse {
        val key = getKey(config)
        val json = buildJsonObject {
            if (config.ranges.contains(SyncRange.Hosts)) {
                val hostsContent = encodeHosts(key)
                if (log.isDebugEnabled) {
                    log.debug("Push encryptedHosts: {}", hostsContent)
                }
                put("Hosts", hostsContent)

                val tagsContent = encodeTags(key)
                if (log.isDebugEnabled) {
                    log.debug("Push encryptedTags: {}", tagsContent)
                }
                put("Tags", tagsContent)
            }

            if (config.ranges.contains(SyncRange.Snippets)) {
                val snippetsContent = encodeSnippets(key)
                if (log.isDebugEnabled) {
                    log.debug("Push encryptedSnippets: {}", snippetsContent)
                }
                put("Snippets", snippetsContent)
            }

            if (config.ranges.contains(SyncRange.KeyPairs)) {
                val keysContent = encodeKeys(key)
                if (log.isDebugEnabled) {
                    log.debug("Push encryptedKeys: {}", keysContent)
                }
                put("KeyPairs", keysContent)
            }

            if (config.ranges.contains(SyncRange.KeywordHighlights)) {
                val keywordHighlightsContent = encodeKeywordHighlights(key)
                if (log.isDebugEnabled) {
                    log.debug("Push keywordHighlights: {}", keywordHighlightsContent)
                }
                put("KeywordHighlights", keywordHighlightsContent)
            }

            if (config.ranges.contains(SyncRange.Macros)) {
                val macrosContent = encodeMacros(key)
                if (log.isDebugEnabled) {
                    log.debug("Push macros: {}", macrosContent)
                }
                put("Macros", macrosContent)
            }

            if (config.ranges.contains(SyncRange.Keymap)) {
                val keymapsContent = encodeKeymaps()
                if (log.isDebugEnabled) {
                    log.debug("Push keymaps: {}", keymapsContent)
                }
                put("Keymaps", keymapsContent)
            }

            val deletedData = encodeDeletedData(config)
            if (log.isDebugEnabled) {
                log.debug("Push DeletedData: {}", deletedData)
            }
            put("DeletedData", deletedData)
        }

        val response = httpClient.newCall(
            newRequestBuilder(config).put(
                ohMyJson.encodeToString(json)
                    .toRequestBody("application/json".toMediaType())
            ).build()
        ).execute()

        if (response.isSuccessful.not()) {
            throw responseException(response)
        }
        IOUtils.closeQuietly(response)

        return GistResponse(config = config, gists = emptyList())
    }

    override fun getKey(config: SyncConfig): ByteArray {
        return deriveKey(config.gistId, getFilePath(config))
    }

    private fun newRequestBuilder(config: SyncConfig): Request.Builder {
        val appRootId = getAppRootId(config)
        return Request.Builder()
            .header("Authorization", "Bearer ${config.token}")
            .url(getContentUrl(appRootId, config))
    }

    private fun getAppRootId(config: SyncConfig): String {
        val response = httpClient.newCall(
            Request.Builder()
                .header("Authorization", "Bearer ${config.token}")
                .url(getAppRootUrl())
                .get()
                .build()
        ).execute()

        if (response.isSuccessful.not()) {
            throw responseException(response)
        }

        val text = response.use { resp -> resp.body.use { it.string() } }
        return ohMyJson.parseToJsonElement(text).jsonObject.getValue("id").jsonPrimitive.content
    }

    private fun responseException(response: okhttp3.Response): ResponseException {
        val message = response.use { resp ->
            resp.body.string().takeIf { it.isNotBlank() } ?: "Response code: ${resp.code}"
        }
        return ResponseException(response.code, message, response)
    }
}
