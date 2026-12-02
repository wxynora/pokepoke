package app.pokepoke.connect

import app.pokepoke.core.ChatConnector
import app.pokepoke.core.ChatRequest
import app.pokepoke.core.SelfTouch
import app.pokepoke.core.TouchRequest
import app.pokepoke.core.TurnItem
import app.pokepoke.core.TurnPayload
import java.io.IOException
import java.io.InterruptedIOException
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject

/** Where the player's own backend lives and how to authenticate. The URL may carry query parameters. */
data class BackendConfig(val baseUrl: String, val authHeader: String, val token: String)

/** Features the backend announced in `GET /ping`. */
data class BackendFeatures(val protocol: Int, val sessionStream: Boolean)

class BackendHttpException(val code: Int, message: String) : IOException(message)

/**
 * pokepoke custom-backend protocol v1 (see docs/custom-backend.md).
 *
 * `POST {base}/events` submits what is new this turn. The backend answers in one of three shapes:
 *  - `{"job_id": …}`: an async job, followed on `GET {base}/jobs/{id}/events/stream?after_seq=N` (SSE). Events carry an
 *    increasing `seq`; ~30 s without a byte (the server sends a heartbeat comment every ~15 s) counts as a drop and the
 *    stream is reopened with the last seen `seq`. If the stream endpoint is missing, it long-polls
 *    `GET {base}/jobs/{id}/events?after_seq=N&wait_ms=…`. A watchdog polls the same endpoint (with `wait_ms=0`) whenever
 *    the stream has been quiet, so gaps and missed endings are recovered.
 *  - `text/event-stream` straight from the POST: heartbeats while thinking, then deltas or the whole reply.
 *  - `{"reply": …}` (or `messages`): a fast backend answering directly.
 * Unknown fields (including the reserved `extensions` object) are ignored, so later additions never break this version.
 */
class CustomBackendConnector(
    private val config: BackendConfig,
    /** A `touch_request` event: the character asking to be kissed or touched somewhere. Called off the main thread. */
    private val onTouchRequest: (TouchRequest) -> Unit = {},
    private val onSelfTouch: (SelfTouch) -> Unit = {},
) : ChatConnector {

    override suspend fun reply(request: ChatRequest, turn: TurnPayload, onDelta: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            val response = submit(turn.toJson(type = "interaction"))
            when (response) {
                is Submitted.Job -> followJob(response.jobId, onDelta)
                is Submitted.Direct -> response.reply.also { if (it.isNotEmpty()) onDelta(it) }
                is Submitted.Streaming -> response.use { readDirectStream(it.source, onDelta) }
            }
        }

    /* ------------------------------------------------------------ submit */

    private sealed interface Submitted {
        data class Job(val jobId: String) : Submitted
        data class Direct(val reply: String) : Submitted
        class Streaming(private val response: Response) : Submitted, AutoCloseable {
            val source: BufferedSource = response.body!!.source()
            override fun close() = response.close()
        }
    }

    /** POSTs the turn; transport failures retry with the same `request_id` (the backend must treat it as idempotent). */
    private suspend fun submit(body: JSONObject): Submitted {
        var attempt = 0
        while (true) {
            coroutineContext.ensureActive()
            try {
                val response = submitClient.newCall(
                    request(url("events")).post(body.toString().toRequestBody(JSON)).build(),
                ).execute()
                if (!response.isSuccessful) response.use { throw httpError(it) }
                val type = response.header("Content-Type").orEmpty()
                if (type.contains("text/event-stream")) return Submitted.Streaming(response)
                val json = response.use { r -> parseJson(r.body?.string().orEmpty()) }
                checkProtocol(json)
                json.optString("job_id").takeIf { it.isNotBlank() }?.let { return Submitted.Job(it) }
                json.errorText()?.let { throw IOException(it) }
                return Submitted.Direct(json.replyText() ?: throw IOException("返回里没有 job_id，也没有 reply"))
            } catch (error: BackendHttpException) {
                if (error.code < 500 || attempt >= 2) throw error
            } catch (error: InterruptedIOException) {
                if (attempt >= 2) throw IOException("提交超时：后端太久没有回应", error)
            } catch (error: IOException) {
                if (attempt >= 2 || error.message?.startsWith("返回") == true) throw error
            }
            attempt++
            delay(1_000L shl attempt)
        }
    }

    /* ------------------------------------------------------------ direct stream from the POST */

    private suspend fun readDirectStream(source: BufferedSource, onDelta: (String) -> Unit): String {
        val text = StringBuilder()
        var final: String? = null
        readSse(source) { data, eventName ->
            val event = parseEvent(data, eventName) ?: return@readSse true
            when (event.type) {
                "delta" -> event.text?.let { text.append(it); onDelta(it) }
                "final" -> final = event.text.orEmpty().also { if (text.isEmpty()) onDelta(it) }
                "error" -> throw IOException(event.text ?: "后端返回错误")
                "touch_request" -> event.request?.let(onTouchRequest)
                "touch_self_action" -> event.selfTouch?.let(onSelfTouch)
                "done" -> return@readSse false
            }
            true
        }
        return final ?: text.toString()
    }

    /* ------------------------------------------------------------ async job */

    private class JobProgress {
        val mutex = Mutex()
        var lastSeq = 0
        val pending = TreeMap<Int, BackendEvent>()
        val text = StringBuilder()
        var final: String? = null
        var failure: String? = null
        var finished = false
        @Volatile var lastProgressAt = System.currentTimeMillis()
    }

    private suspend fun followJob(jobId: String, onDelta: (String) -> Unit): String {
        val progress = JobProgress()

        suspend fun publish(event: BackendEvent) = progress.mutex.withLock {
            if (progress.finished || event.seq <= progress.lastSeq) return@withLock
            progress.pending.putIfAbsent(event.seq, event)
            while (!progress.finished) {
                val next = progress.pending.remove(progress.lastSeq + 1) ?: break
                progress.lastSeq = next.seq
                progress.lastProgressAt = System.currentTimeMillis()
                when (next.type) {
                    "delta" -> next.text?.let { progress.text.append(it); onDelta(it) }
                    "final" -> progress.final = next.text.orEmpty().also { if (progress.text.isEmpty()) onDelta(it) }
                    "error" -> { progress.failure = next.text ?: "后端返回错误"; progress.finished = true }
                    "touch_request" -> next.request?.let(onTouchRequest)
                    "touch_self_action" -> next.selfTouch?.let(onSelfTouch)
                    "done" -> progress.finished = true
                }
            }
        }

        /** Applies a polled snapshot; returns true once the job is over and nothing more is coming. */
        suspend fun applyState(state: JSONObject): Boolean {
            state.optJSONArray("events")?.let { rows ->
                for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { row -> parseEvent(row, null)?.let { publish(it) } }
            }
            val status = state.optString("status").lowercase()
            if (status !in TERMINAL || state.optBoolean("has_more", false)) return false
            progress.mutex.withLock {
                if (!progress.finished) {
                    when (status) {
                        "done" -> if (progress.final == null) state.replyText()?.let { progress.final = it }
                        "error" -> progress.failure = state.errorText() ?: "后端回复失败"
                        "cancelled" -> progress.failure = "后端取消了这次回复"
                    }
                    progress.finished = true
                }
            }
            return true
        }

        var eventsEndpoint: Boolean? = null
        suspend fun poll(waitMillis: Long): JSONObject {
            if (eventsEndpoint != false) {
                try {
                    val client = if (waitMillis > 0) longPollClient else submitClient
                    val state = getJson(client, url("jobs", jobId, "events", query = mapOf(
                        "after_seq" to progress.lastSeq.toString(), "limit" to "100", "wait_ms" to waitMillis.toString(),
                    )))
                    eventsEndpoint = true
                    return state
                } catch (error: BackendHttpException) {
                    if (error.code != 404) throw error
                    eventsEndpoint = false
                }
            }
            return getJson(submitClient, url("jobs", jobId))
        }

        val outcome = try {
            withTimeoutOrNull(JOB_DEADLINE_MS) {
                coroutineScope {
                    // Watchdog: when the stream has been quiet, check the job directly.
                    val watchdog = launch {
                        while (isActive && !progress.finished) {
                            delay(WATCHDOG_INTERVAL_MS)
                            if (System.currentTimeMillis() - progress.lastProgressAt < WATCHDOG_QUIET_MS) continue
                            try {
                                applyState(poll(0))
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: IOException) {
                                // The stream loop or a later pass can still recover.
                            }
                        }
                    }
                    var streamSupported: Boolean? = null
                    var backoff = 0
                    while (!progress.finished) {
                        try {
                            if (streamSupported != false) {
                                val path = url("jobs", jobId, "events", "stream", query = mapOf("after_seq" to progress.lastSeq.toString()))
                                streamClient.stream(request(path, sse = true).get().build()) { response ->
                                    if (!response.isSuccessful) throw httpError(response)
                                    streamSupported = true
                                    backoff = 0
                                    readSse(response.body!!.source()) { data, name ->
                                        parseEvent(data, name)?.let { publish(it) }
                                        !progress.finished
                                    }
                                }
                            } else {
                                applyState(poll(LONG_POLL_WAIT_MS))
                                backoff = 0
                            }
                        } catch (error: BackendHttpException) {
                            if (streamSupported == null && error.code in setOf(404, 405, 501)) streamSupported = false
                            else if (error.code in 400..499 && error.code != 408 && error.code != 429) throw error
                            else backoff++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: IOException) {
                            // Dropped or silent for 30 s: resume from the last seq after a short pause.
                            backoff++
                        }
                        if (!progress.finished && backoff > 0) {
                            delay((500L shl backoff.coerceAtMost(4)).coerceAtMost(8_000L))
                            // Catch up on anything missed while disconnected before reopening.
                            runCatching { applyState(poll(0)) }.onFailure { if (it is CancellationException) throw it }
                        }
                    }
                    watchdog.cancel()
                    true
                }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { cancelJob(jobId) }
            throw cancelled
        }
        if (outcome == null) {
            withContext(NonCancellable) { cancelJob(jobId) }
            throw IOException("等了太久还没有回复，已取消")
        }
        progress.failure?.let { throw IOException(it) }
        return progress.final ?: progress.text.toString()
    }

    private fun cancelJob(jobId: String) {
        runCatching {
            submitClient.newCall(request(url("jobs", jobId, "cancel")).post("{}".toRequestBody(JSON)).build()).execute().close()
        }
    }

    /* ------------------------------------------------------------ ping & diagnosis */

    suspend fun features(): BackendFeatures? = withContext(Dispatchers.IO) {
        runCatching {
            val json = getJson(submitClient, url("ping"))
            BackendFeatures(json.optInt("protocol", 1), json.optJSONObject("features")?.optBoolean("session_stream") == true)
        }.getOrNull()
    }

    /** The connection test: each stage reported on its own line. */
    suspend fun diagnose(probe: TurnPayload): List<String> = withContext(Dispatchers.IO) {
        val lines = mutableListOf<String>()
        lines += try {
            val json = getJson(submitClient, url("ping"))
            checkProtocol(json)
            val session = json.optJSONObject("features")?.optBoolean("session_stream") == true
            "探活 /ping：通（协议 ${json.optInt("protocol", 1)}${if (session) "，支持主动消息" else ""}）"
        } catch (error: BackendHttpException) {
            if (error.code == 404) "探活 /ping：没有这个接口（可选，不影响使用）" else "探活 /ping：${error.message}"
        } catch (error: IOException) {
            return@withContext lines + "探活 /ping：连不上（${error.message ?: error.javaClass.simpleName}）"
        }
        val submitted = try {
            submit(probe.toJson(type = "ping"))
        } catch (error: IOException) {
            return@withContext lines + "提交 /events：失败（${error.message}）"
        }
        when (submitted) {
            is Submitted.Direct -> return@withContext lines + "提交 /events：通（直接返回 JSON）" + "接收流 / 断线续接：这种返回方式不需要"
            is Submitted.Streaming -> {
                val ok = submitted.use { runCatching { readDirectStream(it.source) {} }.isSuccess }
                return@withContext lines + "提交 /events：通（直接以流返回）" +
                    (if (ok) "接收流：收到了完整回复" else "接收流：流在中途断开") + "断线续接：这种返回方式不需要"
            }
            is Submitted.Job -> lines += "提交 /events：通（异步任务 ${submitted.jobId.take(12)}）"
        }
        val jobId = (submitted as Submitted.Job).jobId
        var firstSeq = 0
        lines += try {
            val path = url("jobs", jobId, "events", "stream", query = mapOf("after_seq" to "0"))
            streamClient.stream(request(path, sse = true).get().build()) { response ->
                if (!response.isSuccessful) throw httpError(response)
                var heartbeat = false
                withTimeoutOrNull(25_000L) {
                    readSse(response.body!!.source(), onHeartbeat = { heartbeat = true }) { data, name ->
                        val event = parseEvent(data, name)
                        if (event != null) firstSeq = event.seq
                        event == null
                    }
                }
                when {
                    firstSeq > 0 -> "接收流：通（收到 seq=$firstSeq）"
                    heartbeat -> "接收流：通（只收到心跳，任务还没出结果）"
                    else -> "接收流：连上了，但 25 秒内没有任何数据"
                }
            }
        } catch (error: BackendHttpException) {
            if (error.code in setOf(404, 405, 501)) "接收流：没有流接口，将改用长轮询" else "接收流：${error.message}"
        } catch (error: IOException) {
            "接收流：失败（${error.message}）"
        }
        lines += if (firstSeq <= 0) "断线续接：没有拿到事件序号，跳过" else try {
            val path = url("jobs", jobId, "events", "stream", query = mapOf("after_seq" to firstSeq.toString()))
            streamClient.stream(request(path, sse = true).get().build()) { response ->
                if (!response.isSuccessful) throw httpError(response)
                var repeated = false
                withTimeoutOrNull(8_000L) {
                    readSse(response.body!!.source()) { data, name ->
                        val event = parseEvent(data, name)
                        if (event != null && event.seq <= firstSeq) repeated = true
                        event == null || event.type != "done"
                    }
                }
                if (repeated) "断线续接：重连后收到了重复的旧事件（after_seq 没有生效）" else "断线续接：通（after_seq=$firstSeq 之后没有重复）"
            }
        } catch (error: IOException) {
            "断线续接：失败（${error.message}）"
        }
        cancelJob(jobId)
        lines
    }

    /* ------------------------------------------------------------ session stream (proactive messages) */

    /**
     * Follows `GET {base}/stream?after_seq=N` while the caller's coroutine lives, reconnecting after drops or 30 s of
     * silence. Each message event is handed to [onMessage] with its seq, in order.
     */
    suspend fun followSession(
        afterSeq: Int,
        onTouchRequest: suspend (seq: Int, request: TouchRequest) -> Unit = { _, _ -> },
        onSelfTouch: suspend (seq: Int, action: SelfTouch) -> Unit = { _, _ -> },
        onMessage: suspend (seq: Int, text: String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        var last = afterSeq
        var backoff = 0
        while (isActive) {
            try {
                val path = url("stream", query = mapOf("after_seq" to last.toString()))
                streamClient.stream(request(path, sse = true).get().build()) { response ->
                    if (!response.isSuccessful) throw httpError(response)
                    backoff = 0
                    readSse(response.body!!.source()) { data, name ->
                        val event = parseEvent(data, name)
                        if (event != null && event.seq > last) {
                            last = event.seq
                            if (event.type == "message" || event.type == "final") event.text?.takeIf { it.isNotBlank() }?.let { onMessage(event.seq, it) }
                            if (event.type == "touch_request") event.request?.let { onTouchRequest(event.seq, it) }
                            event.selfTouch?.let { onSelfTouch(event.seq, it) }
                        }
                        true
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: BackendHttpException) {
                if (error.code in 400..499 && error.code != 408 && error.code != 429) return@withContext
                backoff++
            } catch (_: IOException) {
                backoff++
            }
            delay((1_000L shl backoff.coerceIn(0, 5)).coerceAtMost(30_000L))
        }
    }

    /* ------------------------------------------------------------ plumbing */

    private fun url(vararg segments: String, query: Map<String, String> = emptyMap()): HttpUrl {
        val base = config.baseUrl.trim().toHttpUrlOrNull() ?: throw IOException("接口地址格式不对")
        val builder = base.newBuilder()
        // Drop a trailing empty segment ("…/pokepoke/") so paths join cleanly; the base's own query stays.
        if (base.pathSegments.lastOrNull() == "") builder.removePathSegment(base.pathSegments.size - 1)
        segments.forEach { builder.addPathSegment(it) }
        query.forEach { (k, v) -> builder.setQueryParameter(k, v) }
        return builder.build()
    }

    private fun request(url: HttpUrl, sse: Boolean = false): Request.Builder = Request.Builder().url(url)
        .header("Accept", if (sse) "text/event-stream" else "application/json, text/event-stream")
        .header("X-Pokepoke-Protocol", PROTOCOL.toString())
        .apply {
            val token = config.token.trim()
            if (token.isNotEmpty()) {
                val name = config.authHeader.trim().ifEmpty { "Authorization" }
                val value = if (name.equals("Authorization", ignoreCase = true) && ' ' !in token) "Bearer $token" else token
                header(name, value)
            }
        }

    private fun getJson(client: OkHttpClient, url: HttpUrl): JSONObject =
        client.newCall(request(url).get().build()).execute().use { response ->
            if (!response.isSuccessful) throw httpError(response)
            parseJson(response.body?.string().orEmpty())
        }

    private fun httpError(response: Response): BackendHttpException {
        val body = runCatching { response.peekBody(2048).string() }.getOrDefault("")
        val detail = runCatching { JSONObject(body).errorText() }.getOrNull()
        val hint = when (response.code) {
            401, 403 -> "鉴权失败，检查 Token 和请求头名"
            404 -> "路径不存在，检查接口地址"
            426 -> "后端要求更新的 App 版本"
            in 500..599 -> "后端出错"
            else -> "请求被拒绝"
        }
        return BackendHttpException(response.code, "HTTP ${response.code}：$hint${detail?.let { "（$it）" } ?: ""}")
    }

    private fun checkProtocol(json: JSONObject) {
        val required = json.optInt("min_protocol", 1)
        if (required > PROTOCOL) throw IOException("后端要求协议 $required，这个 App 只支持到 $PROTOCOL，请更新 App")
    }

    private companion object {
        const val PROTOCOL = 1
        val JSON = "application/json; charset=utf-8".toMediaType()
        val TERMINAL = setOf("done", "error", "cancelled")
        const val JOB_DEADLINE_MS = 10 * 60_000L
        const val WATCHDOG_INTERVAL_MS = 10_000L
        const val WATCHDOG_QUIET_MS = 20_000L
        const val LONG_POLL_WAIT_MS = 20_000L

        /** Fast or heartbeat-sending backends answer well inside this. */
        val submitClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(75, TimeUnit.SECONDS).build()

        /** 30 s without a byte (heartbeats arrive every ~15 s) means the stream has dropped. */
        val streamClient: OkHttpClient = submitClient.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()

        val longPollClient: OkHttpClient = submitClient.newBuilder().readTimeout(LONG_POLL_WAIT_MS + 15_000L, TimeUnit.MILLISECONDS).build()
    }
}

/**
 * Runs a streaming call whose blocking reads abort as soon as the calling coroutine is cancelled
 * (clearing the chat, a timeout), instead of waiting for the socket's read timeout.
 */
private suspend fun <T> OkHttpClient.stream(request: Request, block: suspend (Response) -> T): T = coroutineScope {
    val call = newCall(request)
    val guard = launch {
        try {
            kotlinx.coroutines.awaitCancellation()
        } finally {
            call.cancel()
        }
    }
    try {
        call.execute().use { block(it) }
    } finally {
        guard.cancel()
    }
}

/* ---------------------------------------------------------------- wire format */

internal data class BackendEvent(
    val seq: Int, val type: String, val text: String?, val request: TouchRequest? = null,
    val selfTouch: SelfTouch? = null,
)

private fun parseJson(body: String): JSONObject =
    runCatching { JSONObject(body) }.getOrElse { throw IOException("返回的不是 JSON") }

/** One event from data JSON. `type` may come from the JSON or the SSE `event:` line; legacy shapes are accepted too. */
internal fun parseEvent(data: String, eventName: String?): BackendEvent? {
    if (data == "[DONE]") return BackendEvent(Int.MAX_VALUE, "done", null)
    val json = runCatching { JSONObject(data) }.getOrNull() ?: return null
    return parseEvent(json, eventName)
}

internal fun parseEvent(json: JSONObject, eventName: String?): BackendEvent? {
    val seq = json.optInt("seq", 0)
    val type = json.optString("type").ifBlank { json.optString("kind") }.ifBlank { eventName.orEmpty() }.ifBlank {
        when {
            json.has("delta") -> "delta"
            json.has("reply") -> "final"
            json.has("error") -> "error"
            else -> ""
        }
    }.lowercase()
    if (type.isBlank()) return null
    if (type == "touch_request") return BackendEvent(seq, type, null, parseTouchRequest(json.optJSONObject("request") ?: json))
    if (type == "touch_self_action") {
        val row = json.optJSONObject("payload") ?: json
        val action = SelfTouch.parse(row.optString("region"), row.optString("action"),
            row.optString("intensity"), row.optString("speed"), row.optString("action_id"))
        return BackendEvent(seq, type, null, selfTouch = action)
    }
    val text = when (type) {
        "error" -> json.errorText() ?: json.optString("text").ifEmpty { null }
        "delta" -> json.optString("text").ifEmpty { json.optString("delta") }.ifEmpty { null }
        else -> json.replyText() ?: json.optString("text").ifEmpty { null }
    }
    return BackendEvent(seq, type, text)
}

/** `{request_id?, region, action: "kiss"|"touch", retry_reply?}`; null when region or action is missing. */
internal fun parseTouchRequest(json: JSONObject): TouchRequest? {
    val region = json.optString("region").trim().ifEmpty { return null }
    val action = TouchRequest.Action.parse(json.optString("action")) ?: return null
    return TouchRequest(
        requestId = json.optString("request_id").trim().ifEmpty { "tr_${app.pokepoke.core.newId()}" },
        region = region,
        action = action,
        retryReply = json.optString("retry_reply").trim().ifEmpty { TouchRequest.DEFAULT_RETRY },
    )
}

private fun JSONObject.replyText(): String? {
    optJSONArray("messages")?.let { list -> return (0 until list.length()).joinToString("\n") { list.optString(it) } }
    return optString("reply").ifEmpty { null } ?: optString("text").ifEmpty { null } ?: optString("content").ifEmpty { null }
}

private fun JSONObject.errorText(): String? {
    val error = opt("error") ?: return null
    return when (error) {
        is JSONObject -> error.optString("message").ifBlank { error.optString("code") }.ifBlank { "后端返回错误" }
        is String -> error.ifBlank { null }
        else -> null
    } ?: optString("message").ifBlank { null }
}

/**
 * Reads server-sent events until the source ends or [onEvent] returns false. Comment lines (": …") are heartbeats.
 * Multi-line `data:` fields are joined with newlines, as the SSE format specifies.
 */
private suspend fun readSse(
    source: BufferedSource,
    onHeartbeat: () -> Unit = {},
    onEvent: suspend (data: String, eventName: String?) -> Boolean,
) {
    val data = StringBuilder()
    var name: String? = null
    while (true) {
        coroutineContext.ensureActive()
        val line = source.readUtf8Line() ?: break
        when {
            line.isEmpty() -> {
                if (data.isNotEmpty()) {
                    val keepGoing = onEvent(data.toString(), name)
                    data.clear()
                    name = null
                    if (!keepGoing) return
                }
            }
            line.startsWith(":") -> onHeartbeat()
            line.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").removePrefix(" "))
            }
            line.startsWith("event:") -> name = line.removePrefix("event:").trim()
        }
    }
    if (data.isNotEmpty()) onEvent(data.toString(), name)
}

/** The request body: protocol, ids, names, the ready-to-use message, and the structured items behind it. */
private fun TurnPayload.toJson(type: String): JSONObject = JSONObject()
    .put("protocol", 1)
    .put("type", type)
    .put("request_id", requestId)
    .put("session_id", sessionId)
    .put("sent_at", sentAtMillis)
    .put("names", JSONObject().put("user", names.user).put("character", names.character))
    .put("message", message)
    .put("text", text ?: JSONObject.NULL)
    .put("regions", JSONArray(regions))
    .put("fulfills_request_id", fulfillsRequestId ?: JSONObject.NULL)
    .put("touches", JSONArray().apply {
        touches.forEach { t ->
            put(JSONObject()
                .put("id", t.action.id)
                .put("tool", t.action.tool.name.lowercase())
                .put("gesture", t.action.gesture.name.lowercase())
                .put("from", t.action.from ?: JSONObject.NULL)
                .put("to", t.action.to ?: JSONObject.NULL)
                .put("prompt_text", t.promptText)
                .put("notice_text", t.noticeText))
        }
    })
    .put("items", JSONArray().apply {
        items.forEach { item ->
            when (item) {
                is TurnItem.Touch -> put(JSONObject().put("kind", "touch").put("touch_id", item.action.id).put("text", item.promptText))
                is TurnItem.Text -> put(JSONObject().put("kind", "text").put("text", item.text))
            }
        }
    })
