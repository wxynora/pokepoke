package app.pokepoke.core

/** One line in the visible conversation. */
data class ChatEntry(
    val id: String = newId(),
    val kind: Kind,
    val text: String,
    val atMillis: Long,
    val streaming: Boolean = false,
    /** For touch notices: what the character receives (second person). The visible [text] is third person. */
    val promptText: String? = null,
    /** For touch notices: the structured actions behind the text. */
    val touches: List<TouchAction> = emptyList(),
) {
    enum class Kind { NOTICE, USER, CHARACTER, ERROR }
}

/** Settings that shape the prompt. */
data class Persona(val names: Names, val prompt: String)

enum class TurnRole { USER, ASSISTANT }

data class ChatTurn(val role: TurnRole, val text: String)

data class ChatRequest(val system: String, val turns: List<ChatTurn>)

/**
 * Something that answers as the character. Implementations: offline demo (core), OpenAI-compatible and
 * the Claude API (platform modules, since they need an HTTP stack).
 */
interface ChatConnector {
    /**
     * Streams text through [onDelta] as it arrives and returns the full reply. Throws on failure.
     * [request] is the whole recent conversation (for services that keep no memory); [turn] is only what is new
     * since the last reply (for backends that keep their own conversation and memory).
     */
    suspend fun reply(request: ChatRequest, turn: TurnPayload, onDelta: (String) -> Unit): String
}

/** Default session: the backend's main conversation. Split by session only on purpose. */
const val MAIN_SESSION = "main"

/** One new thing the player did since the last reply, in the order it happened. */
sealed interface TurnItem {
    data class Touch(val action: TouchAction, val promptText: String, val noticeText: String) : TurnItem
    data class Text(val text: String) : TurnItem
}

/**
 * What is new in this send, for backends that keep their own memory. [message] is ready to feed into an existing
 * chat pipeline as one user message: every touch line prefixed 【触碰】 and typed lines as written, merged in the
 * order they happened, so a backend that reads only [message] loses nothing.
 */
data class TurnPayload(
    val requestId: String,
    val sessionId: String,
    val sentAtMillis: Long,
    val names: Names,
    val items: List<TurnItem>,
    /** Names of the regions painted on the current photo: the places the character may ask to be touched. */
    val regions: List<String> = emptyList(),
    /** Set when this send answers the character's touch request. */
    val fulfillsRequestId: String? = null,
) {
    val message: String
        get() = items.joinToString("\n") { item ->
            when (item) {
                is TurnItem.Touch -> "【触碰】${item.promptText}"
                is TurnItem.Text -> item.text
            }
        }

    /** Typed text only, or null when this send is touches alone. */
    val text: String?
        get() = items.filterIsInstance<TurnItem.Text>().joinToString("\n") { it.text }.ifEmpty { null }

    val touches: List<TurnItem.Touch> get() = items.filterIsInstance<TurnItem.Touch>()

    companion object {
        /** The items in [entries] after the entry [deliveredUpTo] (all of them when null): what the backend hasn't seen yet. */
        fun fromEntries(
            entries: List<ChatEntry>,
            deliveredUpTo: String?,
            requestId: String,
            sessionId: String,
            sentAtMillis: Long,
            names: Names,
            regions: List<String> = emptyList(),
            fulfillsRequestId: String? = null,
        ): TurnPayload {
            val start = deliveredUpTo?.let { id -> entries.indexOfFirst { it.id == id } + 1 } ?: 0
            val items = entries.drop(start.coerceAtLeast(0)).flatMap { entry ->
                when (entry.kind) {
                    ChatEntry.Kind.USER -> listOf(TurnItem.Text(entry.text))
                    ChatEntry.Kind.NOTICE -> if (entry.touches.isNotEmpty()) {
                        entry.touches.map { TurnItem.Touch(it, it.toCharacter(names), it.notice(names)) }
                    } else {
                        // Restored from an older history file without structured touches.
                        (entry.promptText ?: entry.text).lines().filter { it.isNotBlank() }.map {
                            TurnItem.Touch(TouchAction(TouchGesture.TAP), it, it)
                        }
                    }
                    else -> emptyList()
                }
            }
            return TurnPayload(requestId, sessionId, sentAtMillis, names, items, regions, fulfillsRequestId)
        }
    }
}

fun buildSystemPrompt(persona: Persona, regions: List<String> = emptyList()): String {
    val n = persona.names
    val base = persona.prompt.trim().ifEmpty { "你是${n.character}，正在和${n.user}聊天。" }
    return """
        |$base
        |
        |你在扮演「${n.character}」，对方叫「${n.user}」。${n.user}正隔着手机屏幕看着你的照片，能用手、羽毛、软鞭、捏来触碰你，也能亲你。
        |以「【触碰】」开头的消息是${n.user}刚刚做的动作，按动作发生在你身上来回应：说出你的感受和反应，不要复述动作本身。
        |其他消息是${n.user}打字说的话。
        |用口语、简短地回复，像发消息一样。每一行会显示成一个单独的气泡，一次回复一到四行。不要用 Markdown，不要写旁白括号以外的说明。
        """.trimMargin() + touchRequestInstructions(n, regions).let { if (it.isEmpty()) "" else "\n$it" }
}

/**
 * The conversation as alternating user / assistant turns. Notices become "【触碰】…" user lines; consecutive
 * lines of the same side are merged so every API sees a clean alternation. Errors are left out.
 *
 * Only the recent part of the saved history is sent: at most [maxEntries] entries and about [maxChars]
 * characters, dropping the oldest turns first.
 */
fun buildTurns(entries: List<ChatEntry>, maxEntries: Int = 60, maxChars: Int = 12_000): List<ChatTurn> {
    val turns = mutableListOf<ChatTurn>()
    entries.takeLast(maxEntries).forEach { entry ->
        val (role, text) = when (entry.kind) {
            ChatEntry.Kind.NOTICE -> TurnRole.USER to "【触碰】${entry.promptText ?: entry.text}"
            ChatEntry.Kind.USER -> TurnRole.USER to entry.text
            ChatEntry.Kind.CHARACTER -> TurnRole.ASSISTANT to entry.text
            ChatEntry.Kind.ERROR -> return@forEach
        }
        if (text.isBlank()) return@forEach
        val last = turns.lastOrNull()
        if (last != null && last.role == role) turns[turns.lastIndex] = ChatTurn(role, last.text + "\n" + text)
        else turns += ChatTurn(role, text)
    }
    while (turns.size > 1 && turns.sumOf { it.text.length } > maxChars) turns.removeAt(0)
    while (turns.firstOrNull()?.role == TurnRole.ASSISTANT) turns.removeAt(0)
    return turns
}

/** Splits a reply into chat bubbles: one per non-empty line. */
fun bubbleTexts(text: String, assistantReply: Boolean = false): List<String> =
    text.lines().map { it.trim() }.filter {
        it.isNotEmpty() && !isTouchRequestLine(it) && !isSelfTouchLine(it) &&
            !SELF_TOUCH_PREFIX.startsWith(it) && (!assistantReply || bareSelfTouchFields(it) == null)
    }
