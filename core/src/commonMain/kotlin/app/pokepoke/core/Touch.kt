package app.pokepoke.core

import kotlin.random.Random

/** What a finger (or a pair of fingers, or lips) did on the glass. */
enum class TouchGesture {
    TAP, HOLD, STROKE, KISS,

    /** Two fingers closing on one spot; only produced by the pinch tool. */
    SQUEEZE,
}

enum class TouchTool(val label: String) {
    HAND("手"), FEATHER("羽毛"), SOFT_WHIP("软鞭"), PINCH("捏"), LICK("舔"),
}

/**
 * How one action reads in words. [actor] is who touches (the player's name), [recipient] is how the touched
 * character is referred to: their name for the on-screen notice, "你" for the text the character receives.
 */
fun describeTouch(tool: TouchTool, gesture: TouchGesture, from: String?, to: String?, actor: String, recipient: String): String {
    val place = from?.let { "${recipient}的$it" } ?: "${recipient}面前的玻璃"
    fun hand(): String = when (gesture) {
        TouchGesture.TAP -> "${actor}用指尖轻轻碰了一下${place}。"
        TouchGesture.HOLD -> "${actor}用指腹贴着${place}，停了一会儿。"
        TouchGesture.STROKE -> if (from != null && to != null && from != to) {
            "${actor}用指腹从${recipient}的${from}轻轻抚到${recipient}的${to}。"
        } else {
            "${actor}用指腹轻轻抚过${place}。"
        }
        TouchGesture.KISS -> when (from) {
            null -> "${actor}亲了${recipient}一下。"
            "嘴", "嘴唇" -> "${actor}亲了${place}。"
            else -> "${actor}亲了一下${place}。"
        }
        TouchGesture.SQUEEZE -> pinchText(gesture, from, actor, recipient)
    }
    if (gesture == TouchGesture.KISS) return hand()
    return when (tool) {
        TouchTool.HAND -> hand()
        TouchTool.PINCH -> pinchText(gesture, from, actor, recipient)
        TouchTool.LICK -> when {
            gesture == TouchGesture.STROKE && from != null && to != null && from != to ->
                "${actor}沿着${recipient}的${from}舔到${recipient}的${to}，留下一道水痕。"
            gesture == TouchGesture.STROKE -> "${actor}舔过${place}，留下一道水痕。"
            gesture == TouchGesture.HOLD -> "${actor}贴着${place}舔了舔。"
            else -> "${actor}轻轻舔了一下${place}。"
        }
        TouchTool.FEATHER -> when (gesture) {
            TouchGesture.TAP -> "${actor}用羽毛尖轻轻碰了一下${place}。"
            TouchGesture.HOLD -> "${actor}用羽毛尖贴着${place}停了一会儿。"
            TouchGesture.STROKE -> if (from != null && to != null && from != to) {
                "${actor}用羽毛尖从${place}轻轻扫到${recipient}的${to}。"
            } else {
                "${actor}用羽毛尖轻轻扫过${place}。"
            }
            else -> hand()
        }
        TouchTool.SOFT_WHIP -> when (gesture) {
            TouchGesture.TAP -> "${actor}用鞭梢在${place}抽了一记。"
            TouchGesture.HOLD -> "${actor}一鞭重重抽在${place}。"
            TouchGesture.STROKE -> {
                val landing = to?.let { "${recipient}的$it" } ?: "${recipient}面前的玻璃"
                if (from != to) "${actor}斜斜一甩软鞭，鞭梢掠过${place}，抽在${landing}。"
                else "${actor}斜斜一甩软鞭，鞭梢抽在${place}。"
            }
            else -> hand()
        }
    }
}

private fun pinchText(gesture: TouchGesture, from: String?, actor: String, recipient: String): String {
    val place = from?.let { "${recipient}的$it" }
    return when (gesture) {
        TouchGesture.TAP -> place?.let { "${actor}捏了捏$it。" } ?: "${actor}隔着玻璃捏了捏${recipient}。"
        TouchGesture.HOLD -> place?.let { "${actor}捏住${it}不放。" } ?: "${actor}隔着玻璃捏住${recipient}不放。"
        TouchGesture.STROKE -> place?.let { "${actor}捏着${it}揉了揉。" } ?: "${actor}隔着玻璃捏着${recipient}揉了揉。"
        TouchGesture.SQUEEZE -> place?.let { "${actor}用力捏了一下$it。" } ?: "${actor}隔着玻璃用力捏了${recipient}一下。"
        TouchGesture.KISS -> describeTouch(TouchTool.HAND, gesture, from, null, actor, recipient)
    }
}

/** Display and prompt names, both set by the player in Settings. */
data class Names(val user: String, val character: String)

data class TouchAction(
    val gesture: TouchGesture,
    val from: String? = null,
    val to: String? = null,
    val tool: TouchTool = TouchTool.HAND,
    val id: String = newId(),
) {
    /** Second person, as the character receives it. */
    fun toCharacter(names: Names): String = describeTouch(tool, gesture, from, to, names.user, "你")

    /** Third person, as the centered notice the player sees. */
    fun notice(names: Names): String = describeTouch(tool, gesture, from, to, names.user, names.character)
}

/** A finger's contact: shorter than 3 mm of travel is a tap or a hold, depending on how long it stayed. */
fun classifyTouch(durationMillis: Long, reachMillimeters: Double): TouchGesture = when {
    reachMillimeters >= 3.0 -> TouchGesture.STROKE
    durationMillis >= 350 -> TouchGesture.HOLD
    else -> TouchGesture.TAP
}

/** Random, URL-safe id (no platform UUID in common code). */
fun newId(): String {
    val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
    return buildString(20) { repeat(20) { append(alphabet[Random.nextInt(alphabet.length)]) } }
}
