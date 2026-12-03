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

/** A complete, standalone machine command whose prefix is missing. */
internal fun bareSelfTouchFields(line: String): List<String>? {
    val fields = line.split('|', '｜').map(String::trim)
    if (fields.size != 4 || fields[1].isEmpty()) return null
    val action = fields[0].lowercase()
    val intensity = fields[2].lowercase()
    val speed = fields[3].trimEnd('。', '.').lowercase()
    if (action !in listOf("stroke", "pinch")) return null
    if (SelfTouch.Intensity.entries.none { it.name.equals(intensity, ignoreCase = true) }) return null
    if (SelfTouch.Speed.entries.none { it.name.equals(speed, ignoreCase = true) }) return null
    return listOf(action, fields[1], intensity, speed)
}

fun extractSelfTouch(reply: String, bridgeRegions: List<String>? = null): Pair<String, SelfTouch?> {
    var taggedAction: SelfTouch? = null
    var bridgeAction: SelfTouch? = null
    val lines = reply.lines()
    val body = lines.filterNot { line ->
        if (isSelfTouchLine(line)) {
            if (taggedAction == null) {
                val fields = line.trimStart().removePrefix(SELF_TOUCH_PREFIX).split('|', '｜')
                taggedAction = SelfTouch.parse(fields.getOrNull(1), fields.getOrNull(0), fields.getOrNull(2), fields.getOrNull(3))
            }
            true
        } else if (bridgeRegions != null) {
            val fields = bareSelfTouchFields(line)
            if (fields != null && bridgeAction == null && fields[1] in bridgeRegions) {
                bridgeAction = SelfTouch.parse(fields[1], fields[0], fields[2], fields[3])
            }
            fields != null
        } else {
            false
        }
    }
    return (if (body.size == lines.size) reply else body.joinToString("\n").trim()) to (taggedAction ?: bridgeAction)
}
