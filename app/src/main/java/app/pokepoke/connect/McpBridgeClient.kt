package app.pokepoke.connect

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** How the AI side of the bridge is doing, as the status dot shows it. */
enum class BridgeState { LISTENING, RECONNECTING, IDLE, OFFLINE }

/** Something the bridge pushed to the phone. */
sealed interface BridgeNotice {
    val id: Int
    data class Reply(override val id: Int, val text: String) : BridgeNotice
    data class Expired(override val id: Int, val seq: Int) : BridgeNotice
    data class Delivered(override val id: Int, val seq: Int) : BridgeNotice
    data class TouchRequested(override val id: Int, val request: app.pokepoke.core.TouchRequest) : BridgeNotice
}

data class BridgeAccepted(val seq: Int, val state: BridgeState)

/**
 * The phone's side of the pokepoke MCP bridge (mcp-bridge/ in this repo): sends touches and messages as events,
 * and follows `GET /app/stream` for the AI's replies, the status light and expiry notices. The pairing token goes in
 * `Authorization: Bearer`.
 */
class McpBridgeClient(private val baseUrl: String, private val token: String) {

    suspend fun send(
        requestId: String,
        message: String,
        text: String?,
        touches: JSONArray,
        sentAt: Long,
        regions: List<String> = emptyList(),
        fulfillsRequestId: String? = null,
    ): BridgeAccepted =
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("request_id", requestId)
                .put("message", message)
                .put("text", text ?: JSONObject.NULL)
                .put("touches", touches)
                .put("sent_at", sentAt)
                .put("regions", JSONArray(regions))
                .put("fulfills_request_id", fulfillsRequestId ?: JSONObject.NULL)
            accepted(post("app/events", body))
        }

    suspend fun resend(seq: Int): BridgeAccepted = withContext(Dispatchers.IO) {
        accepted(post("app/resend", JSONObject().put("seq", seq)))
    }

    suspend fun ping(): String = withContext(Dispatchers.IO) {
        val json = call(Request.Builder().url(url("app/ping")).get())
        "桥接：通（AI ${stateLabel(parseState(json.optString("state")))}）"
    }

    /**
     * Follows the stream while the caller lives: every notice after [afterId] in order, and the state whenever it
     * changes. Reconnects after drops or 30 s of silence (the bridge sends a heartbeat every 15 s), reporting OFFLINE
     * while it can't connect.
     */
    suspend fun follow(afterId: Int, onState: suspend (BridgeState) -> Unit, onNotice: suspend (BridgeNotice) -> Unit) =
        withContext(Dispatchers.IO) {
            var last = afterId
            var backoff = 0
            var everConnected = false
            while (isActive) {
                var failed = false
                try {
                    val request = authorized(Request.Builder().url(url("app/stream", "after" to last.toString()))
                        .header("Accept", "text/event-stream")).get().build()
                    coroutineScope {
                        val call = streamClient.newCall(request)
                        val guard = launch { try { awaitCancellation() } finally { call.cancel() } }
                        try {
                            call.execute().use { response ->
                                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                                backoff = 0
                                everConnected = true
                                val source = response.body!!.source()
                                while (true) {
                                    val line = source.readUtf8Line() ?: break
                                    if (!line.startsWith("data:")) continue
                                    val json = runCatching { JSONObject(line.removePrefix("data:").trim()) }.getOrNull() ?: continue
                                    when (json.optString("kind")) {
                                        "state" -> onState(parseState(json.optString("state")))
                                        "reply" -> json.optInt("id").takeIf { it > last }?.let { id ->
                                            last = id
                                            onNotice(BridgeNotice.Reply(id, json.optString("text")))
                                        }
                                        "expired" -> json.optInt("id").takeIf { it > last }?.let { id ->
                                            last = id
                                            onNotice(BridgeNotice.Expired(id, json.optInt("seq")))
                                        }
                                        "touch_request" -> json.optInt("id").takeIf { it > last }?.let { id ->
                                            last = id
                                            parseTouchRequest(json)?.let { onNotice(BridgeNotice.TouchRequested(id, it)) }
                                        }
                                        "delivered" -> json.optInt("id").takeIf { it > last }?.let { id ->
                                            last = id
                                            onNotice(BridgeNotice.Delivered(id, json.optInt("seq")))
                                        }
                                    }
                                }
                            }
                        } finally {
                            guard.cancel()
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    failed = true
                    backoff++
                }
                // A clean EOF or the first hiccup reconnects right away without flashing grey/offline.
                if (!everConnected || (failed && backoff >= 2)) {
                    onState(BridgeState.OFFLINE)
                }
                val waitMs = if (!failed && backoff == 0) 300L else (1_000L shl backoff.coerceIn(0, 4)).coerceAtMost(15_000L)
                delay(waitMs)
            }
        }

    private fun accepted(json: JSONObject) = BridgeAccepted(json.optInt("seq"), parseState(json.optString("waiter_status")))

    private fun post(path: String, body: JSONObject): JSONObject =
        call(Request.Builder().url(url(path)).post(body.toString().toRequestBody(JSON)))

    private fun call(builder: Request.Builder): JSONObject =
        client.newCall(authorized(builder).build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(body).optJSONObject("error")?.optString("message") }.getOrNull()
                throw IOException(when (response.code) {
                    401 -> "配对 Token 不对"
                    404 -> "地址不对，找不到桥接"
                    else -> "HTTP ${response.code}"
                } + (detail?.takeIf { it.isNotBlank() && response.code !in setOf(401, 404) }?.let { "（$it）" } ?: ""))
            }
            runCatching { JSONObject(body) }.getOrElse { throw IOException("桥接返回的不是 JSON") }
        }

    private fun authorized(builder: Request.Builder) =
        builder.apply { if (token.isNotBlank()) header("Authorization", "Bearer ${token.trim()}") }

    private fun url(path: String, vararg query: Pair<String, String>): HttpUrl {
        val base = baseUrl.trim().toHttpUrlOrNull() ?: throw IOException("桥接地址格式不对")
        val builder = base.newBuilder()
        if (base.pathSegments.lastOrNull() == "") builder.removePathSegment(base.pathSegments.size - 1)
        builder.addPathSegments(path)
        query.forEach { (k, v) -> builder.setQueryParameter(k, v) }
        return builder.build()
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
        private val streamClient = client.newBuilder().readTimeout(45, TimeUnit.SECONDS).build()

        fun parseState(value: String): BridgeState = when (value.uppercase()) {
            "LISTENING" -> BridgeState.LISTENING
            "RECONNECTING" -> BridgeState.RECONNECTING
            "IDLE" -> BridgeState.IDLE
            else -> BridgeState.OFFLINE
        }

        fun stateLabel(state: BridgeState) = when (state) {
            BridgeState.LISTENING -> "正在等你"
            BridgeState.RECONNECTING -> "马上回来"
            BridgeState.IDLE -> "暂时不在"
            BridgeState.OFFLINE -> "连不上桥接"
        }
    }
}
