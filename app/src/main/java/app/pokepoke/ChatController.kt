package app.pokepoke

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pokepoke.connect.BridgeNotice
import app.pokepoke.connect.BridgeState
import app.pokepoke.connect.CustomBackendConnector
import app.pokepoke.connect.McpBridgeClient
import app.pokepoke.connect.OpenAiConnector
import app.pokepoke.core.MAIN_SESSION
import app.pokepoke.core.TurnPayload
import app.pokepoke.core.newId
import kotlinx.coroutines.withContext
import app.pokepoke.core.ChatConnector
import app.pokepoke.core.ChatEntry
import app.pokepoke.core.ChatRequest
import app.pokepoke.core.OfflineDemoConnector
import app.pokepoke.core.TouchAction
import app.pokepoke.core.SelfTouch
import app.pokepoke.core.extractSelfTouch
import app.pokepoke.core.TouchRequest
import app.pokepoke.core.extractTouchRequest
import app.pokepoke.core.buildSystemPrompt
import app.pokepoke.core.buildTurns
import app.pokepoke.data.ChatHistoryStore
import app.pokepoke.data.ConnectionMode
import app.pokepoke.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The conversation: touch notices, typed lines and the character's replies, saved on the device through
 * [history] after every finished change, so it survives restarts. The most recent turns go to the AI as
 * context (capped in buildTurns). One reply streams at a time; anything sent meanwhile is answered right after.
 */
class ChatController(
    private val scope: CoroutineScope,
    private val history: ChatHistoryStore,
    private val settings: () -> Settings,
) {
    val entries = mutableStateListOf<ChatEntry>().apply { addAll(history.load()) }

    /** Entries that were already on screen in an earlier run: shown in place, without the pop-in. */
    val restoredIds: Set<String> = entries.mapTo(HashSet()) { it.id }

    // One writer at a time, in the order changes happened.
    private val disk = Dispatchers.IO.limitedParallelism(1)
    var replying by mutableStateOf(false)
        private set

    private var job: Job? = null
    private var again = false
    private val offline = OfflineDemoConnector { settings().names }

    /** Last entry the custom backend has received; it keeps its own memory, so only newer items are sent. */
    private var deliveredUpTo: String? = entries.lastOrNull()?.id

    private var sessionJob: Job? = null
    private var sessionKey: String? = null

    /**
     * Starts or stops following the custom backend's proactive-message stream (`GET {base}/stream`), which is used
     * only when the backend's `/ping` says it supports it.
     */
    fun onSettingsChanged() {
        val current = settings()
        followBridge(current)
        val key = if (current.mode == ConnectionMode.WEBHOOK && current.backendUrl.isNotBlank()) {
            "${current.backendUrl}|${current.backendSessionId}|${current.backendToken.hashCode()}"
        } else null
        if (key == sessionKey) return
        sessionKey = key
        sessionJob?.cancel()
        sessionJob = null
        if (key == null) return
        val connector = CustomBackendConnector(current.backend)
        val seqKey = Integer.toHexString("${current.backendUrl}|${current.backendSessionId}".hashCode())
        sessionJob = scope.launch {
            if (connector.features()?.sessionStream != true) return@launch
            connector.followSession(
                history.sessionSeq(seqKey),
                onTouchRequest = { seq, request ->
                    withContext(Dispatchers.Main) {
                        receiveTouchRequest(request)
                        history.saveSessionSeq(seqKey, seq)
                    }
                },
                onSelfTouch = { seq, action ->
                    withContext(Dispatchers.Main) {
                        receiveSelfTouch(action)
                        history.saveSessionSeq(seqKey, seq)
                    }
                },
            ) { seq, text ->
                withContext(Dispatchers.Main) {
                    appendCharacterReply(text)
                    deliveredUpTo = entries.lastOrNull()?.id
                    history.saveSessionSeq(seqKey, seq)
                    persist()
                }
            }
        }
    }

    fun sendTouch(actions: List<TouchAction>) {
        if (actions.isEmpty()) return
        val names = settings().names
        entries += ChatEntry(
            kind = ChatEntry.Kind.NOTICE,
            text = actions.joinToString("\n") { it.notice(names) },
            promptText = actions.joinToString("\n") { it.toCharacter(names) },
            atMillis = System.currentTimeMillis(),
            touches = actions,
        )
        persist()
        dispatch(entries.last(), answerTouchRequest(actions))
    }

    /* ------------------------------------------------------------ touch requests ("TA 想让你亲亲 TA 的…") */

    /** Region names painted on the current photo; set by the touch page. Requests for other places are ignored. */
    var regions: List<String> = emptyList()

    val selfTouches = mutableStateListOf<SelfTouch>()
    private val seenSelfTouches = linkedSetOf<String>()

    private val selfTouchReplyIds = linkedSetOf<String>()

    fun isSelfTouchReply(id: String): Boolean = id in selfTouchReplyIds

    private fun receiveSelfTouch(action: SelfTouch, replyId: String? = null) {
        if (action.region !in regions) return
        if (replyId != null) {
            selfTouchReplyIds.add(replyId)
            if (selfTouchReplyIds.size > 128) selfTouchReplyIds.remove(selfTouchReplyIds.first())
        }
        if (!seenSelfTouches.add(action.id)) return
        if (seenSelfTouches.size > 128) seenSelfTouches.remove(seenSelfTouches.first())
        selfTouches += action
    }

    private fun appendCharacterReply(raw: String, fromBridge: Boolean = false) {
        val (text, action) = extractSelfTouch(raw, bridgeRegions = regions.takeIf { fromBridge })
        val reply = ChatEntry(kind = ChatEntry.Kind.CHARACTER, text = text, atMillis = System.currentTimeMillis())
        action?.let { receiveSelfTouch(it, reply.id) }
        if (text.isNotBlank()) entries += reply
    }

    /** The character's open request, if any. */
    var touchRequest by mutableStateOf<TouchRequest?>(null)
        private set

    /** The player has seen the request window and dismissed it ("知道了"). */
    var touchRequestSeen by mutableStateOf(false)
        private set

    /** The last send missed the request: show its retry line ("好嘛"). */
    var touchRequestMissed by mutableStateOf(false)
        private set

    private var offlineReplies = 0

    fun receiveTouchRequest(request: TouchRequest) {
        if (regions.isNotEmpty() && request.region !in regions) return
        touchRequest = request
        touchRequestSeen = false
        touchRequestMissed = false
    }

    fun dismissTouchRequest() {
        touchRequestSeen = true
        touchRequestMissed = false
    }

    enum class RequestAttempt { NONE, ANSWERED, MISSED }

    /**
     * While a request is open (and its window dismissed), every touch is checked at once, as in SumiTalk: the first
     * matching contact is sent on its own, answering the request; a wrong one shows the character's retry line.
     * Returns NONE when there is no open request, so the touch is queued as usual.
     */
    fun attemptTouchRequest(actions: List<TouchAction>): RequestAttempt {
        val request = touchRequest ?: return RequestAttempt.NONE
        if (!touchRequestSeen || actions.isEmpty()) return RequestAttempt.NONE
        val match = actions.firstOrNull(request::matches)
        if (match == null) {
            touchRequestMissed = true
            return RequestAttempt.MISSED
        }
        sendTouch(listOf(match))
        return RequestAttempt.ANSWERED
    }

    /** Checks a send against the open request: returns its id when answered (and closes it), or flags a miss. */
    private fun answerTouchRequest(actions: List<TouchAction>): String? {
        val request = touchRequest ?: return null
        return if (request.isFulfilledBy(actions)) {
            touchRequest = null
            touchRequestMissed = false
            request.requestId
        } else {
            touchRequestMissed = true
            null
        }
    }

    /** The offline demo asks now and then, so the window can be tried without any service. */
    private fun maybeOfflineRequest(replyId: String) {
        offlineReplies++
        if (offlineReplies % 4 == 2) regions.firstOrNull()?.let {
            receiveSelfTouch(SelfTouch(it, SelfTouch.Action.PINCH, SelfTouch.Intensity.HEAVY, SelfTouch.Speed.SLOW), replyId)
        }
        if (regions.isEmpty() || touchRequest != null || offlineReplies % 4 != 0) return
        val region = regions.random()
        val action = TouchRequest.Action.entries.random()
        receiveTouchRequest(TouchRequest("tr_${newId()}", region, action, "不是这里啦，是$region"))
    }

    fun sendText(text: String) {
        if (text.isBlank()) return
        entries += ChatEntry(kind = ChatEntry.Kind.USER, text = text.trim(), atMillis = System.currentTimeMillis())
        persist()
        dispatch(entries.last(), null)
    }

    /** MCP mode hands each send to the bridge (the AI answers when it's listening); the others ask for a reply now. */
    private fun dispatch(entry: ChatEntry, fulfills: String?) {
        if (settings().mode == ConnectionMode.MCP) sendToBridge(entry, fulfills) else {
            if (fulfills != null) pendingFulfills = fulfills
            requestReply()
        }
    }

    /** A request answered by a send that hasn't reached the backend yet. */
    private var pendingFulfills: String? = null

    /* ------------------------------------------------------------ MCP bridge */

    /** The AI side's status for the dot; null outside MCP mode. */
    var bridgeState by mutableStateOf<BridgeState?>(null)
        private set

    /** Entry id → the bridge's event seq. */
    private val bridgeSeqs = mutableMapOf<String, Int>()

    /** Entries whose event expired before the AI took it ("已超时未送达"). */
    val expiredEntries = mutableStateListOf<String>()

    private var bridgeJob: Job? = null
    private var bridgeKey: String? = null

    private fun bridgeClient(current: Settings = settings()) = McpBridgeClient(current.mcpBridgeUrl, current.mcpToken)

    private fun sendToBridge(entry: ChatEntry, fulfills: String?) {
        val current = settings()
        val turn = TurnPayload.fromEntries(listOf(entry), null, "req_${newId()}", MAIN_SESSION, entry.atMillis, current.names, regions, fulfills)
        scope.launch {
            try {
                val accepted = bridgeClient(current).send(turn.requestId, turn.message, turn.text, touchesJson(turn), turn.sentAtMillis, turn.regions, turn.fulfillsRequestId)
                bridgeSeqs[entry.id] = accepted.seq
                bridgeState = accepted.state
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                entries += ChatEntry(kind = ChatEntry.Kind.ERROR, text = "没送到桥接：${error.message ?: error.javaClass.simpleName}", atMillis = System.currentTimeMillis())
                persist()
            }
        }
    }

    /** Sends an expired entry again, timestamped now. */
    fun resend(entryId: String) {
        val seq = bridgeSeqs[entryId] ?: return
        scope.launch {
            try {
                val accepted = bridgeClient().resend(seq)
                bridgeSeqs[entryId] = accepted.seq
                expiredEntries.remove(entryId)
                bridgeState = accepted.state
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                entries += ChatEntry(kind = ChatEntry.Kind.ERROR, text = "重新发送失败：${error.message}", atMillis = System.currentTimeMillis())
                persist()
            }
        }
    }

    /** What the player sent since the character last answered, ready to paste into the AI client by hand. */
    fun unansweredText(): String {
        val names = settings().names
        val lastReply = entries.indexOfLast { it.kind == ChatEntry.Kind.CHARACTER }
        val pending = entries.drop(lastReply + 1)
        return TurnPayload.fromEntries(pending, null, "copy", MAIN_SESSION, System.currentTimeMillis(), names).message
    }

    private fun followBridge(current: Settings) {
        val key = if (current.mode == ConnectionMode.MCP && current.mcpBridgeUrl.isNotBlank()) {
            "${current.mcpBridgeUrl}|${current.mcpToken.hashCode()}"
        } else null
        if (key == bridgeKey) return
        bridgeKey = key
        bridgeJob?.cancel()
        bridgeJob = null
        bridgeState = null
        if (key == null) return
        val noticeKey = Integer.toHexString(current.mcpBridgeUrl.hashCode())
        val client = bridgeClient(current)
        bridgeState = BridgeState.OFFLINE
        bridgeJob = scope.launch {
            client.follow(
                afterId = history.bridgeNoticeId(noticeKey),
                onState = { state -> withContext(Dispatchers.Main) { bridgeState = state } },
            ) { notice ->
                withContext(Dispatchers.Main) {
                    when (notice) {
                        is BridgeNotice.Reply -> {
                            appendCharacterReply(notice.text, fromBridge = true)
                            persist()
                        }
                        is BridgeNotice.Expired -> bridgeSeqs.entries.firstOrNull { it.value == notice.seq }?.key?.let { id ->
                            if (id !in expiredEntries) expiredEntries += id
                        }
                        is BridgeNotice.Delivered -> Unit
                        is BridgeNotice.TouchRequested -> receiveTouchRequest(notice.request)
                    }
                    history.saveBridgeNoticeId(noticeKey, notice.id)
                }
            }
        }
    }

    /** Deletes the whole conversation, on screen and on disk. */
    fun clear() {
        job?.cancel()
        entries.clear()
        selfTouches.clear()
        seenSelfTouches.clear()
        selfTouchReplyIds.clear()
        touchRequest = null
        pendingFulfills = null
        deliveredUpTo = null
        scope.launch(disk) { history.clear() }
    }

    private fun persist() {
        val snapshot = entries.toList()
        scope.launch(disk) { runCatching { history.save(snapshot) } }
    }

    private fun connector(current: Settings, replyId: String): ChatConnector = when (current.mode) {
        ConnectionMode.OFFLINE -> offline
        ConnectionMode.OPENAI -> OpenAiConnector(current.openAiBaseUrl, current.openAiKey, current.openAiModel)
        ConnectionMode.WEBHOOK -> CustomBackendConnector(
            current.backend,
            onTouchRequest = { request -> scope.launch(Dispatchers.Main) { receiveTouchRequest(request) } },
            onSelfTouch = { action -> scope.launch(Dispatchers.Main) { receiveSelfTouch(action, replyId) } },
        )
        // Sends go to the bridge instead (see dispatch).
        ConnectionMode.MCP -> offline
    }

    private fun requestReply() {
        if (job?.isActive == true) {
            again = true
            return
        }
        job = scope.launch {
            do {
                again = false
                replyOnce()
            } while (again)
        }
    }

    private fun touchesJson(turn: TurnPayload) = org.json.JSONArray().apply {
        turn.touches.forEach { t ->
            put(org.json.JSONObject().put("id", t.action.id).put("tool", t.action.tool.name.lowercase())
                .put("gesture", t.action.gesture.name.lowercase()).put("from", t.action.from ?: org.json.JSONObject.NULL)
                .put("to", t.action.to ?: org.json.JSONObject.NULL).put("prompt_text", t.promptText))
        }
    }

    private suspend fun replyOnce() {
        val current = settings()
        val request = ChatRequest(buildSystemPrompt(current.personaConfig, regions), buildTurns(entries))
        if (request.turns.isEmpty()) return
        val sentUpTo = entries.lastOrNull()?.id
        val turn = TurnPayload.fromEntries(
            entries = entries.toList(),
            deliveredUpTo = deliveredUpTo,
            requestId = "req_${newId()}",
            sessionId = current.backendSessionId.trim().ifEmpty { MAIN_SESSION },
            sentAtMillis = System.currentTimeMillis(),
            names = current.names,
            regions = regions,
            fulfillsRequestId = pendingFulfills,
        )
        if (current.mode == ConnectionMode.WEBHOOK && turn.items.isEmpty()) return
        val reply = ChatEntry(kind = ChatEntry.Kind.CHARACTER, text = "", atMillis = System.currentTimeMillis(), streaming = true)
        entries += reply
        replying = true
        fun update(transform: (ChatEntry) -> ChatEntry?) {
            val index = entries.indexOfFirst { it.id == reply.id }
            if (index < 0) return
            val next = transform(entries[index])
            if (next == null) entries.removeAt(index) else entries[index] = next
        }
        try {
            val raw = connector(current, reply.id).reply(request, turn) { delta -> update { it.copy(text = it.text + delta) } }
            if (turn.fulfillsRequestId == pendingFulfills) pendingFulfills = null
            // Services without tools ask for touches with a 【请求】 line.
            val (replyBody, selfTouch) = extractSelfTouch(raw)
            val (text, asked) = if (current.mode == ConnectionMode.OPENAI) extractTouchRequest(replyBody) else replyBody to null
            selfTouch?.let { receiveSelfTouch(it, reply.id) }
            update { if (text.isBlank()) null else it.copy(text = text, streaming = false) }
            asked?.let(::receiveTouchRequest)
            if (current.mode == ConnectionMode.OFFLINE) maybeOfflineRequest(reply.id)
            deliveredUpTo = entries.lastOrNull { it.id == reply.id }?.id ?: sentUpTo
        } catch (error: CancellationException) {
            update { null }
            throw error
        } catch (error: Exception) {
            update { null }
            entries += ChatEntry(
                kind = ChatEntry.Kind.ERROR,
                text = "没有收到回复：${error.message ?: error.javaClass.simpleName}",
                atMillis = System.currentTimeMillis(),
            )
        } finally {
            replying = false
            persist()
        }
    }

    // Last: every property above must exist before the streams start.
    init {
        onSettingsChanged()
    }
}
