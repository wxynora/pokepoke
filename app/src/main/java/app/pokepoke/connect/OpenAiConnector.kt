package app.pokepoke.connect

import app.pokepoke.core.ChatConnector
import app.pokepoke.core.ChatRequest
import app.pokepoke.core.TurnPayload
import app.pokepoke.core.TurnRole
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Any service that speaks the OpenAI chat-completions format (streaming, server-sent events). */
class OpenAiConnector(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
) : ChatConnector {
    override suspend fun reply(request: ChatRequest, turn: TurnPayload, onDelta: (String) -> Unit): String = withContext(Dispatchers.IO) {
        require(model.isNotBlank()) { "还没有填模型名" }
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", request.system))
        request.turns.forEach { turn ->
            messages.put(JSONObject().put("role", if (turn.role == TurnRole.USER) "user" else "assistant").put("content", turn.text))
        }
        val body = JSONObject().put("model", model.trim()).put("stream", true).put("messages", messages)
        val http = Request.Builder()
            .url(baseUrl.trim().trimEnd('/') + "/chat/completions")
            .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer ${apiKey.trim()}") }
            .header("Accept", "text/event-stream")
            // OpenRouter's optional app attribution; generic on purpose (no personal details).
            .apply { if ("openrouter.ai" in baseUrl) header("X-Title", "pokepoke") }
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val full = StringBuilder()
        client.newCall(http).execute().use { response ->
            val source = response.body?.source() ?: throw IOException("空响应")
            if (!response.isSuccessful) {
                val detail = runCatching { source.readUtf8().take(300) }.getOrDefault("")
                throw IOException("HTTP ${response.code} ${detail.trim()}")
            }
            while (!source.exhausted()) {
                coroutineContext.ensureActive()
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val json = runCatching { JSONObject(data) }.getOrNull() ?: continue
                // Some services (OpenRouter among them) report failures inside the stream.
                json.optJSONObject("error")?.let { throw IOException(it.optString("message").ifBlank { "服务返回错误" }) }
                val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: continue
                // Android's optString coerces JSON null and other non-text values to strings.
                val delta = (choice.optJSONObject("delta")?.opt("content") as? String).orEmpty()
                    .ifEmpty { (choice.optJSONObject("message")?.opt("content") as? String).orEmpty() }
                if (delta.isNotEmpty()) {
                    full.append(delta)
                    onDelta(delta)
                }
            }
        }
        full.toString()
    }

    private companion object {
        val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }
}
