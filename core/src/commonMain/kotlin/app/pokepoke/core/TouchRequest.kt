package app.pokepoke.core

/**
 * The character asking to be kissed or touched on one of the painted regions ("TA 想让你亲亲 TA 的左脸颊").
 * It comes from the MCP bridge (`poke_request_touch`), a custom backend (`touch_request` event), or, for services
 * without tools, a `【请求】…` line in the reply (see [extractTouchRequest]).
 */
data class TouchRequest(
    val requestId: String,
    val region: String,
    val action: Action,
    /** What the character says when the player touches the wrong place or the wrong way. */
    val retryReply: String,
) {
    enum class Action(val wire: String, val verb: String) {
        KISS("kiss", "亲亲"),
        TOUCH("touch", "摸摸");

        companion object {
            fun parse(value: String?): Action? = when (value?.trim()?.lowercase()) {
                "kiss", "亲亲", "亲" -> KISS
                "touch", "摸摸", "摸" -> TOUCH
                else -> null
            }
        }
    }

    fun message(names: Names): String = "${names.character}想让你${action.verb}TA的$region"

    /**
     * Same rule as SumiTalk: only the hand or pinch counts; a kiss must land on the region, a touch is any non-kiss
     * contact that starts or ends there.
     */
    fun matches(a: TouchAction): Boolean {
        if (a.tool != TouchTool.HAND && a.tool != TouchTool.PINCH) return false
        return when (action) {
            Action.KISS -> a.gesture == TouchGesture.KISS && a.from == region
            Action.TOUCH -> a.gesture != TouchGesture.KISS && (a.from == region || a.to == region)
        }
    }

    /** True when [actions] include a contact that [matches]. */
    fun isFulfilledBy(actions: List<TouchAction>): Boolean = actions.any(::matches)

    companion object {
        const val DEFAULT_RETRY = "不是这里啦……"
    }
}

/** Start of the reply line a model without tools uses to ask for a touch: `【请求】亲亲|左脸颊|不是这里啦`. */
const val TOUCH_REQUEST_PREFIX = "【请求】"

/** True for a reply line that is a touch request and must not be shown as a bubble. */
fun isTouchRequestLine(line: String): Boolean = line.trim().startsWith(TOUCH_REQUEST_PREFIX)

/**
 * Takes the first `【请求】动作|部位|没碰对时说的话` line out of [reply]. Returns the reply without any such lines, and the
 * request (null when there was none or it didn't parse).
 */
fun extractTouchRequest(reply: String, requestId: () -> String = { "tr_${newId()}" }): Pair<String, TouchRequest?> {
    var request: TouchRequest? = null
    val kept = reply.lines().filter { line ->
        if (!isTouchRequestLine(line)) return@filter true
        if (request == null) {
            val parts = line.trim().removePrefix(TOUCH_REQUEST_PREFIX).split('|', '｜').map { it.trim() }
            val action = TouchRequest.Action.parse(parts.getOrNull(0))
            val region = parts.getOrNull(1).orEmpty()
            if (action != null && region.isNotEmpty()) {
                request = TouchRequest(requestId(), region, action, parts.getOrNull(2)?.ifEmpty { null } ?: TouchRequest.DEFAULT_RETRY)
            }
        }
        false
    }
    return kept.joinToString("\n").trim() to request
}

/** System-prompt lines that let a tool-less model ask for a touch, listing the regions it may name. */
fun touchRequestInstructions(names: Names, regions: List<String>): String =
    if (regions.isEmpty()) "" else """
        |照片上画好了这些部位：${regions.joinToString("、")}。
        |偶尔想让${names.user}亲你或摸你其中某个部位时，可以单独写一行：$TOUCH_REQUEST_PREFIX 亲亲|部位|对方没碰对时你说的话（亲亲也可以换成摸摸，部位只能从上面选）。这一行不会显示出来，一次最多一行，不要每次都求。
        |想抚摸或捏自己的某个部位时，只在正文前单独写一行：${SELF_TOUCH_PREFIX}stroke|部位|medium|medium。动作可换 pinch，部位从上面选，力度可选 light / medium / heavy，速度可选 slow / medium / fast。每次最多一行，手机会播放动作。
        """.trimMargin()
