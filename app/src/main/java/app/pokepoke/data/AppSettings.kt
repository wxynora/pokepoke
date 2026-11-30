package app.pokepoke.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.pokepoke.core.MAIN_SESSION
import app.pokepoke.core.Names
import app.pokepoke.core.Persona
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ConnectionMode(val label: String, val hint: String, val available: Boolean = true) {
    OFFLINE("离线演示", "什么都不用填，内置几句回复轮流说"),
    OPENAI("OpenAI 兼容接口", "OpenRouter、DeepSeek、本地 Ollama… 任何兼容 /chat/completions 的服务"),
    WEBHOOK("自建后端", "接进你自己的聊天后端，共用原来的对话和记忆"),
    MCP("MCP 桥接", "让你常用的 AI 客户端（Claude、ChatGPT…）来回应，用它原来的对话和记忆"),
}

data class Settings(
    val characterName: String = "TA",
    val userName: String = "我",
    val persona: String = "",
    val mode: ConnectionMode = ConnectionMode.OFFLINE,
    val openAiBaseUrl: String = OPENROUTER_URL,
    val openAiModel: String = "",
    val openAiKey: String = "",
    val backendUrl: String = "",
    val backendAuthHeader: String = "Authorization",
    val backendToken: String = "",
    val backendSessionId: String = MAIN_SESSION,
    val mcpBridgeUrl: String = "",
    val mcpToken: String = "",
) {
    val names: Names get() = Names(user = userName.ifBlank { "我" }, character = characterName.ifBlank { "TA" })
    val personaConfig: Persona get() = Persona(names, persona)
    val backend: app.pokepoke.connect.BackendConfig get() = app.pokepoke.connect.BackendConfig(backendUrl, backendAuthHeader, backendToken)

    companion object {
        const val OPENROUTER_URL = "https://openrouter.ai/api/v1"
    }
}

/** Plain settings in SharedPreferences; API keys encrypted with a key that never leaves the Android Keystore. */
class SettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secrets = KeystoreSecrets(context.getSharedPreferences("secrets", Context.MODE_PRIVATE))

    fun load(): Settings = Settings(
        characterName = preferences.getString("character", null) ?: "TA",
        userName = preferences.getString("user", null) ?: "我",
        persona = preferences.getString("persona", null).orEmpty(),
        mode = runCatching { ConnectionMode.valueOf(preferences.getString("mode", null) ?: "") }
            .getOrNull()?.takeIf { it.available } ?: ConnectionMode.OFFLINE,
        openAiBaseUrl = preferences.getString("openai_url", null) ?: Settings.OPENROUTER_URL,
        openAiModel = preferences.getString("openai_model", null).orEmpty(),
        openAiKey = secrets.read("openai_key"),
        backendUrl = preferences.getString("backend_url", null).orEmpty(),
        backendAuthHeader = preferences.getString("backend_auth_header", null) ?: "Authorization",
        backendToken = secrets.read("backend_token"),
        backendSessionId = preferences.getString("backend_session", null) ?: MAIN_SESSION,
        mcpBridgeUrl = preferences.getString("mcp_url", null).orEmpty(),
        mcpToken = secrets.read("mcp_token"),
    )

    fun save(settings: Settings) {
        preferences.edit()
            .putString("character", settings.characterName)
            .putString("user", settings.userName)
            .putString("persona", settings.persona)
            .putString("mode", settings.mode.name)
            .putString("openai_url", settings.openAiBaseUrl)
            .putString("openai_model", settings.openAiModel)
            .putString("backend_url", settings.backendUrl)
            .putString("backend_auth_header", settings.backendAuthHeader)
            .putString("backend_session", settings.backendSessionId)
            .putString("mcp_url", settings.mcpBridgeUrl)
            .apply()
        secrets.write("openai_key", settings.openAiKey)
        secrets.write("backend_token", settings.backendToken)
        secrets.write("mcp_token", settings.mcpToken)
        secrets.write("claude_key", "")   // left over from an earlier build that had a Claude connector
    }
}

/** AES-GCM with a non-exportable Keystore key. Stored value: base64(iv) + ":" + base64(ciphertext). */
private class KeystoreSecrets(private val preferences: android.content.SharedPreferences) {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    fun read(name: String): String {
        val stored = preferences.getString(name, null) ?: return ""
        return runCatching {
            val (iv, data) = stored.split(":", limit = 2)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun write(name: String, value: String) {
        if (value.isEmpty()) {
            preferences.edit().remove(name).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encoded = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        preferences.edit().putString(name, encoded).apply()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "pokepoke-api-keys"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
