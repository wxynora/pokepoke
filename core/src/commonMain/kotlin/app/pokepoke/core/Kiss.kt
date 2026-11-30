package app.pokepoke.core

import kotlin.math.abs
import kotlin.math.hypot

/*
 * Kiss detection. A phone has no lip sensor, so a kiss is inferred from what lips do that a fingertip doesn't:
 *  - the face covers the light sensor next to the screen, so the brightness drops sharply *relative* to a moment ago;
 *  - lips land as two or more contacts, about 12–22 mm apart, that move against each other slightly (soft tissue)
 *    instead of sliding together like a rigid hand;
 *  - sometimes three contacts land in a short line (upper lip, lower lip, the middle).
 * All thresholds are experimental, tuned on a handful of phones. See README → "How kiss detection works".
 */

enum class KissResult { TOUCH, PENDING, KISS, CANCELLED }

/** The first darkening can be reported up to ~450 ms after contact on some phones. */
const val KISS_LIGHT_WINDOW_MS = 500L

/** "Dark" means falling to 10% or less of the recent brightness, not an absolute zero (daylight rarely reaches 0 lux). */
const val KISS_DARK_RATIO = 0.1f

/** Brightness reference = brightest non-dark reading in this window, so a face approaching over several reports still counts. */
const val KISS_BRIGHTNESS_WINDOW_MS = 1_500L

private const val LOW_LIGHT_LUX = 10f
private val LIP_PAIR_SPACING_MM = 12.0..22.0
private val LIP_PAIR_MOVEMENT_MM = 0.15..3.0

/** Shape evidence from the raw contacts of one touch. Distances are in screen millimetres. */
class KissShape {
    private val initialVectors = HashMap<Long, DoubleArray>()
    private var closePairActive = false
    private var relativeMovement = false
    private var alignedCluster = false
    private var closePairWithProximity = false

    fun frame(ids: IntArray, x: DoubleArray, y: DoubleArray, near: Boolean) {
        closePairActive = false
        var a = 0
        var b = 0
        var span = 0.0
        for (i in ids.indices) {
            for (j in i + 1 until ids.size) {
                var dx = x[j] - x[i]
                var dy = y[j] - y[i]
                val gap = hypot(dx, dy)
                if (gap > span) { span = gap; a = i; b = j }
                val low = minOf(ids[i], ids[j])
                val high = maxOf(ids[i], ids[j])
                if (ids[i] != low) { dx = -dx; dy = -dy }
                val key = (low.toLong() shl 32) or (high.toLong() and 0xffffffffL)
                val first = initialVectors.getOrPut(key) { doubleArrayOf(dx, dy) }
                val startingGap = hypot(first[0], first[1])
                if (gap < 12 || gap > 22 || startingGap < 12 || startingGap > 22) continue
                // Rigid translation leaves this vector unchanged; rotation or soft deformation changes it.
                val shift = hypot(dx - first[0], dy - first[1])
                if (shift in 0.15..3.0) relativeMovement = true
                closePairActive = true
                if (near) closePairWithProximity = true
            }
        }
        if (ids.size < 3 || span < 12 || span > 32) return
        val ux = (x[b] - x[a]) / span
        val uy = (y[b] - y[a]) / span
        for (i in ids.indices) {
            if (i == a || i == b) continue
            val dx = x[i] - x[a]
            val dy = y[i] - y[a]
            val along = dx * ux + dy * uy
            if (along < 2 || along > span - 2 || abs(dx * uy - dy * ux) > 3) return
        }
        alignedCluster = true
    }

    fun proximity(near: Boolean) {
        if (closePairActive && near) closePairWithProximity = true
    }

    fun lift(id: Int) {
        closePairActive = false
        initialVectors.keys.removeAll { (it ushr 32).toInt() == id || it.toInt() == id }
    }

    fun matches(): Boolean = alignedCluster || closePairWithProximity || relativeMovement
}

/**
 * Combines light, proximity and contact evidence over one touch. Feed it sensor readings and touch events in
 * order; [finishTouch] says whether the contact was a kiss, a plain touch, or needs to wait briefly for a late
 * darkening report ([KissResult.PENDING] → call [observeLight] for up to [KISS_LIGHT_WINDOW_MS]).
 */
class KissGesture {
    private val brightReadings = ArrayDeque<Pair<Long, Float>>()
    var shape = KissShape()
        private set
    private var latestLux: Float? = null
    private var minSpacing = Double.POSITIVE_INFINITY
    private var maxSpacing = Double.NEGATIVE_INFINITY
    private var dark = false
    private var darkReference = 0f
    private var darkenedAt: Long? = null
    private var darkenedDuringContact = false
    private var peakContacts = 0
    private var touching = false
    private var releasedAt: Long? = null

    /** Returns true when this reading turns a just-released touch into a kiss. */
    fun observeLight(lux: Float, now: Long): Boolean {
        if (!lux.isFinite() || lux < 0f) return false
        latestLux = lux
        if (dark) {
            if (lux > darkReference * KISS_DARK_RATIO) {
                dark = false
                brightReadings.clear()
                brightReadings.addLast(now to lux)
            }
            return false
        }
        while (brightReadings.isNotEmpty() && now - brightReadings.first().first > KISS_BRIGHTNESS_WINDOW_MS) {
            brightReadings.removeFirst()
        }
        val reference = brightReadings.maxOfOrNull { it.second } ?: 0f
        val darkened = reference > 0f && lux <= reference * KISS_DARK_RATIO
        if (!darkened) {
            brightReadings.addLast(now to lux)
            return false
        }
        dark = true
        darkReference = reference
        brightReadings.clear()
        if (touching) {
            darkenedDuringContact = true
        } else {
            val release = releasedAt
            if (release != null && now - release in 0..KISS_LIGHT_WINDOW_MS) {
                releasedAt = null
                return true
            }
            darkenedAt = now
        }
        return false
    }

    fun beginTouch(now: Long) {
        darkenedDuringContact = dark && darkenedAt?.let { now - it in 0..KISS_LIGHT_WINDOW_MS } == true
        darkenedAt = null
        releasedAt = null
        shape = KissShape()
        peakContacts = 0
        minSpacing = Double.POSITIVE_INFINITY
        maxSpacing = Double.NEGATIVE_INFINITY
        touching = true
    }

    fun observeProximity(near: Boolean) {
        if (touching) shape.proximity(near)
    }

    fun observeContacts(count: Int) {
        if (touching) peakContacts = maxOf(peakContacts, count)
    }

    /** Spacing of the first two contacts while both stay down. */
    fun observePairSpacing(millimeters: Double) {
        if (!touching || !millimeters.isFinite()) return
        minSpacing = minOf(minSpacing, millimeters)
        maxSpacing = maxOf(maxSpacing, millimeters)
    }

    fun finishTouch(now: Long, cancelled: Boolean, lightAvailable: Boolean): KissResult {
        touching = false
        return when {
            cancelled -> KissResult.CANCELLED
            peakContacts >= 2 && shape.matches() -> KissResult.KISS
            peakContacts < 2 || !lightAvailable -> KissResult.TOUCH
            darkenedDuringContact -> KissResult.KISS
            peakContacts <= 3 && (latestLux ?: Float.POSITIVE_INFINITY) <= LOW_LIGHT_LUX &&
                minSpacing in LIP_PAIR_SPACING_MM && maxSpacing in LIP_PAIR_SPACING_MM &&
                maxSpacing - minSpacing in LIP_PAIR_MOVEMENT_MM -> KissResult.KISS
            else -> {
                releasedAt = now
                KissResult.PENDING
            }
        }
    }

    fun endPending() {
        releasedAt = null
    }

    fun reset() {
        brightReadings.clear()
        latestLux = null
        dark = false
        darkReference = 0f
        darkenedAt = null
        touching = false
        releasedAt = null
    }
}
