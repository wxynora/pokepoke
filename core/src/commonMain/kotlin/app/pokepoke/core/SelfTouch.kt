package app.pokepoke.core

/** The character's own gesture, played on the current photo and never sent as a player's action. */
data class SelfTouch(
    val region: String,
    val action: Action,
    val intensity: Intensity = Intensity.MEDIUM,
    val speed: Speed = Speed.MEDIUM,
    val id: String = newId(),
) {
    enum class Action { STROKE, PINCH }
    enum class Intensity(val pressure: Float) { LIGHT(.56f), MEDIUM(1f), HEAVY(1.52f) }
    enum class Speed(val pace: Float) { SLOW(1.26f), MEDIUM(1f), FAST(.76f) }

    companion object {
        fun parse(region: String?, action: String?, intensity: String?, speed: String?, id: String? = null): SelfTouch? {
            val name = region?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val kind = when (action?.trim()?.lowercase()) {
                "stroke", "抚摸" -> Action.STROKE
                "pinch", "捏" -> Action.PINCH
                else -> return null
            }
            return SelfTouch(
                name, kind,
                Intensity.entries.firstOrNull { it.name.equals(intensity?.trim(), ignoreCase = true) } ?: Intensity.MEDIUM,
                Speed.entries.firstOrNull { it.name.equals(speed?.trim(), ignoreCase = true) } ?: Speed.MEDIUM,
                id?.takeIf { it.isNotBlank() } ?: newId(),
            )
        }
    }
}

const val SELF_TOUCH_PREFIX = "【自触】"

fun isSelfTouchLine(line: String): Boolean = line.trimStart().startsWith(SELF_TOUCH_PREFIX)

fun extractSelfTouch(reply: String): Pair<String, SelfTouch?> {
    var action: SelfTouch? = null
    val body = reply.lines().filterNot { line ->
        if (!isSelfTouchLine(line)) return@filterNot false
        if (action == null) {
            val fields = line.trimStart().removePrefix(SELF_TOUCH_PREFIX).split('|', '｜')
            action = SelfTouch.parse(fields.getOrNull(1), fields.getOrNull(0), fields.getOrNull(2), fields.getOrNull(3))
        }
        true
    }
    return (if (body.size == reply.lines().size) reply else body.joinToString("\n").trim()) to action
}
