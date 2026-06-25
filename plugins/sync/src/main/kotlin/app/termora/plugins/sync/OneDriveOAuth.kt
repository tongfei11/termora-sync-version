package app.termora.plugins.sync

import app.termora.Application
import app.termora.Application.ohMyJson
import app.termora.ApplicationScope
import app.termora.OptionPane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.Request
import org.apache.commons.lang3.StringUtils
import java.awt.Component
import java.net.URI

class OneDriveOAuth private constructor() {
    companion object {
        private const val AUTHORITY = "https://login.microsoftonline.com/common/oauth2/v2.0"
        private const val DEVICE_CODE_URL = "$AUTHORITY/devicecode"
        private const val TOKEN_URL = "$AUTHORITY/token"
        private const val SCOPE = "offline_access Files.ReadWrite User.Read"
        private const val DEVICE_CODE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
        private const val ACCESS_TOKEN_REFRESH_THRESHOLD_MS = 60_000L

        fun getInstance(): OneDriveOAuth {
            return ApplicationScope.forApplicationScope().getOrCreate(OneDriveOAuth::class) { OneDriveOAuth() }
        }
    }

    private val sync get() = SyncProperties.getInstance()
    private val httpClient get() = Application.httpClient

    fun isAuthorized(): Boolean {
        return sync.oneDriveRefreshToken.isNotBlank() ||
                sync.oneDriveAccessToken.isNotBlank() &&
                sync.oneDriveAccessTokenExpiresAt > System.currentTimeMillis() + ACCESS_TOKEN_REFRESH_THRESHOLD_MS
    }

    suspend fun authorize(parent: Component?) {
        val clientId = getClientId()
        val deviceCode = requestDeviceCode(clientId)

        withContext(Dispatchers.Swing) {
            openBrowser(deviceCode.verificationUriComplete.ifBlank { deviceCode.verificationUri })
            OptionPane.showMessageDialog(
                parent,
                SyncI18n.getString("termora.settings.sync.onedrive.authorize.message")
                    .replace("{0}", deviceCode.verificationUri)
                    .replace("{1}", deviceCode.userCode)
            )
        }

        val token = pollToken(clientId, deviceCode)
        storeToken(token)
    }

    fun getValidAccessToken(): String {
        val now = System.currentTimeMillis()
        if (sync.oneDriveAccessToken.isNotBlank() &&
            sync.oneDriveAccessTokenExpiresAt > now + ACCESS_TOKEN_REFRESH_THRESHOLD_MS
        ) {
            return sync.oneDriveAccessToken
        }

        if (sync.oneDriveRefreshToken.isBlank()) {
            throw IllegalStateException(SyncI18n.getString("termora.settings.sync.onedrive.authorize.required"))
        }

        val token = refreshToken(getClientId(), sync.oneDriveRefreshToken)
        storeToken(token)
        return token.accessToken
    }

    private fun requestDeviceCode(clientId: String): DeviceCodeResponse {
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("scope", SCOPE)
            .build()
        val json = executeForm(DEVICE_CODE_URL, body)
        return DeviceCodeResponse(
            deviceCode = json.string("device_code"),
            userCode = json.string("user_code"),
            verificationUri = json.string("verification_uri"),
            verificationUriComplete = json.optionalString("verification_uri_complete"),
            expiresIn = json.long("expires_in"),
            interval = json.optionalLong("interval") ?: 5L,
        )
    }

    private suspend fun pollToken(clientId: String, deviceCode: DeviceCodeResponse): TokenResponse {
        val startedAt = System.currentTimeMillis()
        var interval = deviceCode.interval.coerceAtLeast(1L)
        while (System.currentTimeMillis() - startedAt < deviceCode.expiresIn * 1000L) {
            delay(interval * 1000L)
            val body = FormBody.Builder()
                .add("grant_type", DEVICE_CODE_GRANT_TYPE)
                .add("client_id", clientId)
                .add("device_code", deviceCode.deviceCode)
                .build()
            val response = httpClient.newCall(
                Request.Builder().url(TOKEN_URL).post(body).build()
            ).execute()
            val text = response.use { it.body.string() }
            val json = parseJson(text)

            if (response.isSuccessful) {
                return tokenResponse(json)
            }

            when (json.optionalString("error")) {
                "authorization_pending" -> Unit
                "slow_down" -> interval += 5L
                "authorization_declined" -> throw IllegalStateException(
                    SyncI18n.getString("termora.settings.sync.onedrive.authorize.declined")
                )

                "expired_token" -> throw IllegalStateException(
                    SyncI18n.getString("termora.settings.sync.onedrive.authorize.expired")
                )

                else -> throw IllegalStateException(formatOAuthError(response.code, json, text))
            }
        }

        throw IllegalStateException(SyncI18n.getString("termora.settings.sync.onedrive.authorize.expired"))
    }

    private fun refreshToken(clientId: String, refreshToken: String): TokenResponse {
        val body = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", clientId)
            .add("refresh_token", refreshToken)
            .add("scope", SCOPE)
            .build()
        return tokenResponse(executeForm(TOKEN_URL, body))
    }

    private fun executeForm(url: String, body: FormBody): JsonObject {
        val response = httpClient.newCall(Request.Builder().url(url).post(body).build()).execute()
        val text = response.use { it.body.string() }
        val json = parseJson(text)
        if (!response.isSuccessful) {
            throw IllegalStateException(formatOAuthError(response.code, json, text))
        }
        return json
    }

    private fun tokenResponse(json: JsonObject): TokenResponse {
        return TokenResponse(
            accessToken = json.string("access_token"),
            refreshToken = json.optionalString("refresh_token"),
            expiresIn = json.optionalLong("expires_in") ?: 3600L,
        )
    }

    private fun storeToken(token: TokenResponse) {
        sync.oneDriveAccessToken = token.accessToken
        if (token.refreshToken.isNotBlank()) {
            sync.oneDriveRefreshToken = token.refreshToken
        }
        sync.oneDriveAccessTokenExpiresAt = System.currentTimeMillis() + token.expiresIn * 1000L
    }

    private fun getClientId(): String {
        return StringUtils.firstNonBlank(
            System.getProperty("termora.onedrive.client-id"),
            System.getenv("TERMORA_ONEDRIVE_CLIENT_ID"),
        ) ?: throw IllegalStateException(SyncI18n.getString("termora.settings.sync.onedrive.client-id.required"))
    }

    private fun openBrowser(url: String) {
        runCatching { Application.browse(URI.create(url)) }
    }

    private fun parseJson(text: String): JsonObject {
        return runCatching { ohMyJson.parseToJsonElement(text).jsonObject }
            .getOrElse { throw IllegalStateException(text.ifBlank { it.message ?: "Invalid OAuth response" }) }
    }

    private fun formatOAuthError(code: Int, json: JsonObject, raw: String): String {
        val error = json.optionalString("error")
        val description = json.optionalString("error_description")
        return if (error.isNotBlank() || description.isNotBlank()) {
            "OAuth response: $code\n$error\n$description".trim()
        } else {
            "OAuth response: $code\n$raw".trim()
        }
    }

    private fun JsonObject.string(name: String): String {
        return optionalString(name).ifBlank { throw IllegalStateException("Missing OAuth response field: $name") }
    }

    private fun JsonObject.optionalString(name: String): String {
        return this[name]?.jsonPrimitive?.content ?: StringUtils.EMPTY
    }

    private fun JsonObject.long(name: String): Long {
        return optionalLong(name) ?: throw IllegalStateException("Missing OAuth response field: $name")
    }

    private fun JsonObject.optionalLong(name: String): Long? {
        return optionalString(name).toLongOrNull()
    }

    private data class DeviceCodeResponse(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String,
        val expiresIn: Long,
        val interval: Long,
    )

    private data class TokenResponse(
        val accessToken: String,
        val refreshToken: String,
        val expiresIn: Long,
    )
}
