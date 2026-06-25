package app.termora.plugins.sync

import app.termora.*
import app.termora.AES.CBC.aesCBCDecrypt
import app.termora.AES.CBC.aesCBCEncrypt
import app.termora.AES.decodeBase64
import app.termora.AES.encodeBase64String
import app.termora.Application.ohMyJson
import app.termora.account.AccountManager
import app.termora.account.AccountOwner
import app.termora.database.DatabaseChangedExtension
import app.termora.database.OwnerType
import app.termora.highlight.KeywordHighlight
import app.termora.highlight.KeywordHighlightManager
import app.termora.keymap.Keymap
import app.termora.keymap.KeymapManager
import app.termora.keymgr.KeyManager
import app.termora.keymgr.OhKeyPair
import app.termora.macro.Macro
import app.termora.macro.MacroManager
import app.termora.snippet.Snippet
import app.termora.snippet.SnippetManager
import app.termora.tag.Tag
import app.termora.tag.TagManager
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import javax.swing.SwingUtilities

abstract class SafetySyncer : Syncer {
    companion object {
        private val log = LoggerFactory.getLogger(SafetySyncer::class.java)
    }

    protected val description = "${Application.getName()} config"
    protected val httpClient get() = Application.httpClient
    protected val hostManager get() = HostManager.getInstance()
    protected val keyManager get() = KeyManager.getInstance()
    protected val keywordHighlightManager get() = KeywordHighlightManager.getInstance()
    protected val macroManager get() = MacroManager.getInstance()
    protected val keymapManager get() = KeymapManager.getInstance()
    protected val snippetManager get() = SnippetManager.getInstance()
    protected val deleteDataManager get() = DeleteDataManager.getInstance()
    protected val accountManager get() = AccountManager.getInstance()
    protected val tagManager get() = TagManager.getInstance()
    protected val accountOwner
        get() = AccountOwner(
            id = accountManager.getAccountId(),
            name = accountManager.getEmail(),
            type = OwnerType.User
        )

    protected fun decodeHosts(text: String, deletedData: List<DeletedData>, config: SyncConfig) {
        val key = getKey(config)
        val trimmedHosts = ohMyJson.decodeFromString<TrimmedHostSyncFile>(text)
        require(trimmedHosts.schema == TRIMMED_SYNC_SCHEMA) {
            "Unsupported host sync schema: ${trimmedHosts.schema}"
        }
        val hosts = hostManager.hosts().associateBy { it.id }

        for (record in trimmedHosts.records) {
            if (record.protocol !in SUPPORTED_TRIMMED_PROTOCOLS) {
                if (log.isInfoEnabled) {
                    log.info(
                        "Skip unsupported host from sync. id={} protocol={} name={} updateDate={}",
                        record.id,
                        record.protocol,
                        record.name,
                        record.updateDate
                    )
                }
                continue
            }

            val oldHost = hosts[record.id]

            // 如果本地的修改时间大于云端时间，那么跳过
            if (oldHost != null) {
                if (oldHost.updateDate >= record.updateDate) {
                    continue
                }
            }

            try {
                val iv = getIv(record.id)
                val host = TrimmedSyncCodec.decodeHostPayload(record.payload, key, iv)
                SwingUtilities.invokeLater { hostManager.addHost(host, DatabaseChangedExtension.Source.Sync) }
            } catch (e: Exception) {
                if (log.isWarnEnabled) {
                    log.warn("Decode host: ${record.id} failed. error: {}", e.message, e)
                }
            }
        }

        SwingUtilities.invokeLater {
            deletedData.forEach {
                hostManager.removeHost(it.id)
            }
        }

        if (log.isDebugEnabled) {
            log.debug("Decode hosts: {}", text)
        }
    }

    protected fun encodeHosts(key: ByteArray): String {
        val records = mutableListOf<TrimmedHostRecord>()
        for (host in hostManager.hosts()) {
            if (host.isTemporary) continue
            if (host.protocol !in SUPPORTED_TRIMMED_PROTOCOLS) continue

            val iv = getIv(host.id)
            records.add(
                TrimmedHostRecord(
                    id = host.id,
                    protocol = host.protocol,
                    name = host.name,
                    updateDate = host.updateDate,
                    payload = TrimmedSyncCodec.encodeHostPayload(host, key, iv),
                )
            )
        }

        return ohMyJson.encodeToString(TrimmedHostSyncFile(records = records))
    }

    protected fun encodeDeletedData(config: SyncConfig): String {
        return ohMyJson.encodeToString(deleteDataManager.getDeletedData())
    }

    protected fun decodeDeletedData(text: String, config: SyncConfig): List<DeletedData> {
        val deletedData = ohMyJson.decodeFromString<List<DeletedData>>(text).toMutableList()
        // 和本地融合
        deletedData.addAll(deleteDataManager.getDeletedData())
        return deletedData
    }

    protected fun decodeSnippets(text: String, deletedData: List<DeletedData>, config: SyncConfig) {
        // aes key
        val key = getKey(config)
        val encryptedSnippets = ohMyJson.decodeFromString<List<Snippet>>(text)
        val snippets = snippetManager.snippets().associateBy { it.id }

        for (encryptedSnippet in encryptedSnippets) {
            val oldHost = snippets[encryptedSnippet.id]

            // 如果一样，则无需配置
            if (oldHost != null) {
                if (oldHost.updateDate >= encryptedSnippet.updateDate) {
                    continue
                }
            }

            try {
                // aes iv
                val iv = getIv(encryptedSnippet.id)
                val snippet = encryptedSnippet.copy(
                    name = encryptedSnippet.name.decodeBase64().aesCBCDecrypt(key, iv).decodeToString(),
                    parentId = encryptedSnippet.parentId.decodeBase64().aesCBCDecrypt(key, iv).decodeToString(),
                    snippet = encryptedSnippet.snippet.decodeBase64().aesCBCDecrypt(key, iv).decodeToString(),
                )
                SwingUtilities.invokeLater { snippetManager.addSnippet(snippet) }
            } catch (e: Exception) {
                if (log.isWarnEnabled) {
                    log.warn("Decode snippet: ${encryptedSnippet.id} failed. error: {}", e.message, e)
                }
            }
        }

        SwingUtilities.invokeLater {
            deletedData.forEach {
                snippetManager.removeSnippet(it.id)
            }
        }

        if (log.isDebugEnabled) {
            log.debug("Decode Snippets: {}", text)
        }
    }

    protected fun encodeSnippets(key: ByteArray): String {
        val snippets = mutableListOf<Snippet>()
        for (snippet in snippetManager.snippets()) {
            // aes iv
            val iv = getIv(snippet.id)
            snippets.add(
                snippet.copy(
                    name = snippet.name.aesCBCEncrypt(key, iv).encodeBase64String(),
                    snippet = snippet.snippet.aesCBCEncrypt(key, iv).encodeBase64String(),
                    parentId = snippet.parentId.aesCBCEncrypt(key, iv).encodeBase64String(),
                )
            )
        }
        return ohMyJson.encodeToString(snippets)

    }

    protected fun decodeKeys(text: String, deletedData: List<DeletedData>, config: SyncConfig) {
        val key = getKey(config)
        val trimmedKeys = ohMyJson.decodeFromString<TrimmedKeyPairSyncFile>(text)
        require(trimmedKeys.schema == TRIMMED_SYNC_SCHEMA) {
            "Unsupported key sync schema: ${trimmedKeys.schema}"
        }
        val keys = keyManager.getOhKeyPairs().associateBy { it.id }

        for (record in trimmedKeys.records) {
            val k = keys[record.id]
            if (k != null) {
                if (k.updateDate > record.updateDate) {
                    continue
                }
            }

            try {
                val iv = getIv(record.id)
                val keyPair = TrimmedSyncCodec.decodeKeyPairPayload(record.payload, key, iv)
                SwingUtilities.invokeLater { keyManager.addOhKeyPair(keyPair, accountOwner) }
            } catch (e: Exception) {
                if (log.isWarnEnabled) {
                    log.warn("Decode key: ${record.id} failed. error: {}", e.message, e)
                }
            }
        }

        SwingUtilities.invokeLater {
            deletedData.forEach {
                keyManager.removeOhKeyPair(it.id)
            }
        }

        if (log.isDebugEnabled) {
            log.debug("Decode keys: {}", text)
        }
    }

    protected fun encodeKeys(key: ByteArray): String {
        val records = mutableListOf<TrimmedKeyPairRecord>()
        for (keyPair in keyManager.getOhKeyPairs()) {
            val iv = getIv(keyPair.id)
            records.add(
                TrimmedKeyPairRecord(
                    id = keyPair.id,
                    name = keyPair.name,
                    updateDate = keyPair.updateDate,
                    payload = TrimmedSyncCodec.encodeKeyPairPayload(keyPair, key, iv),
                )
            )
        }
        return ohMyJson.encodeToString(TrimmedKeyPairSyncFile(records = records))
    }

    protected fun decodeKeywordHighlights(text: String, deletedData: List<DeletedData>, config: SyncConfig) {
        // aes key
        val key = getKey(config)
        val encryptedKeywordHighlights = ohMyJson.decodeFromString<List<KeywordHighlight>>(text)
        val keywordHighlights = keywordHighlightManager.getKeywordHighlights().associateBy { it.id }

        for (e in encryptedKeywordHighlights) {
            val keywordHighlight = keywordHighlights[e.id]
            if (keywordHighlight != null) {
                if (keywordHighlight.updateDate >= e.updateDate) {
                    continue
                }
            }

            try {
                // aes iv
                val iv = getIv(e.id)
                keywordHighlightManager.addKeywordHighlight(
                    e.copy(
                        keyword = e.keyword.decodeBase64().aesCBCDecrypt(key, iv).decodeToString(),
                        description = e.description.decodeBase64().aesCBCDecrypt(key, iv).decodeToString(),
                    ), accountOwner
                )
            } catch (ex: Exception) {
                if (log.isWarnEnabled) {
                    log.warn("Decode KeywordHighlight: ${e.id} failed. error: {}", ex.message, ex)
                }
            }
        }

        SwingUtilities.invokeLater {
            deletedData.forEach {
                keywordHighlightManager.removeKeywordHighlight(it.id)
            }
        }

        if (log.isDebugEnabled) {
            log.debug("Decode KeywordHighlight: {}", text)
        }
    }

    protected fun encodeKeywordHighlights(key: ByteArray): String {
        val keywordHighlights = mutableListOf<KeywordHighlight>()
        for (ownerId in accountManager.getOwnerIds()) {
            for (keywordHighlight in keywordHighlightManager.getKeywordHighlights(ownerId)) {
                // aes iv
                val iv = getIv(keywordHighlight.id)
                val encryptedKeyPair = keywordHighlight.copy(
                    keyword = keywordHighlight.keyword.aesCBCEncrypt(key, iv).encodeBase64String(),
                    description = keywordHighlight.description.aesCBCEncrypt(key, iv).encodeBase64String(),
                )
                keywordHighlights.add(encryptedKeyPair)
            }
        }
        return ohMyJson.encodeToString(keywordHighlights)
    }


    protected fun decodeTags(text: String, deletedData: List<DeletedData>, config: SyncConfig) {
        // aes key
        val key = getKey(config)
        val encryptedTags = runCatching { ohMyJson.decodeFromString<List<Tag>>(text) }.getOrNull() ?: emptyList()
        val tags = accountManager.getOwnerIds().map { tagManager.getTags(it) }
            .flatten().associateBy { it.id }

        for (e in encryptedTags) {
            val tag = tags[e.id]
            if (tag != null) {
                if (tag.updateDate >= e.updateDate) {
                    continue
                }
            }

            try {
                // aes iv
                val iv = getIv(e.id)

                tagManager.addTag(
                    e.copy(
                        text = e.text.decodeBase64().aesCBCDecrypt(key, iv).decodeToString(),
                    ), accountOwner
                )
            } catch (ex: Exception) {
                if (log.isWarnEnabled) {
                    log.warn("Decode Tag: ${e.id} failed. error: {}", ex.message, ex)
                }
            }
        }

        SwingUtilities.invokeLater {
            deletedData.forEach {
                tagManager.removeTag(it.id)
            }
        }

        if (log.isDebugEnabled) {
            log.debug("Decode Tag: {}", text)
        }
    }

    protected fun encodeTags(key: ByteArray): String {
        val tags = mutableListOf<Tag>()
        for (ownerId in accountManager.getOwnerIds()) {
            for (tag in tagManager.getTags(ownerId)) {
                // aes iv
                val iv = getIv(tag.id)
                val encryptedKeyPair = tag.copy(text = tag.text.aesCBCEncrypt(key, iv).encodeBase64String())
                tags.add(encryptedKeyPair)
            }
        }
        return ohMyJson.encodeToString(tags)
    }

    protected fun decodeMacros(text: String, deletedData: List<DeletedData>, config: SyncConfig) {
        // aes key
        val key = getKey(config)
        val encryptedMacros = ohMyJson.decodeFromString<List<Macro>>(text)
        val macros = macroManager.getMacros().associateBy { it.id }
        for (e in encryptedMacros) {
            val macro = macros[e.id]
            if (macro != null) {
                if (macro.updateDate >= e.updateDate) {
                    continue
                }
            }

            try {
                // aes iv
                val iv = getIv(e.id)
                macroManager.addMacro(
                    e.copy(
                        name = e.name.decodeBase64().aesCBCDecrypt(key, iv).decodeToString(),
                        macro = e.macro.decodeBase64().aesCBCDecrypt(key, iv).decodeToString(),
                    )
                )
            } catch (ex: Exception) {
                if (log.isWarnEnabled) {
                    log.warn("Decode Macro: ${e.id} failed. error: {}", ex.message, ex)
                }
            }
        }

        SwingUtilities.invokeLater {
            deletedData.forEach {
                macroManager.removeMacro(it.id)
            }
        }

        if (log.isDebugEnabled) {
            log.debug("Decode Macros: {}", text)
        }
    }

    protected fun encodeMacros(key: ByteArray): String {
        val macros = mutableListOf<Macro>()
        for (macro in macroManager.getMacros()) {
            val iv = getIv(macro.id)
            macros.add(
                macro.copy(
                    name = macro.name.aesCBCEncrypt(key, iv).encodeBase64String(),
                    macro = macro.macro.aesCBCEncrypt(key, iv).encodeBase64String()
                )
            )
        }
        return ohMyJson.encodeToString(macros)
    }

    protected fun decodeKeymaps(text: String, deletedData: List<DeletedData>, config: SyncConfig) {

        val localKeymaps = keymapManager.getKeymaps().associateBy { it.name }
        val remoteKeymaps = ohMyJson.decodeFromString<List<JsonObject>>(text).mapNotNull { Keymap.fromJSON(it) }
        for (keymap in remoteKeymaps) {
            val localKeymap = localKeymaps[keymap.name]
            if (localKeymap != null) {
                if (localKeymap.updateDate > keymap.updateDate) {
                    continue
                }
            }
            keymapManager.addKeymap(keymap)
        }

        SwingUtilities.invokeLater {
            deletedData.forEach {
                keymapManager.removeKeymap(it.id)
            }
        }

        if (log.isDebugEnabled) {
            log.debug("Decode Keymaps: {}", text)
        }
    }

    protected fun encodeKeymaps(): String {
        val keymaps = mutableListOf<JsonObject>()
        for (keymap in keymapManager.getKeymaps()) {
            // 只读的是内置的
            if (keymap.isReadonly) {
                continue
            }
            keymaps.add(keymap.toJSONObject())
        }

        return ohMyJson.encodeToString(keymaps)
    }

    protected open fun getKey(config: SyncConfig): ByteArray {
        return config.token.padEnd(16, '0').toByteArray().copyOfRange(0, 16)
    }

    protected fun getIv(id: String): ByteArray {
        return id.padEnd(16, '0').toByteArray().copyOfRange(0, 16)
    }
}
