package app.pokepoke.ui.touch

import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.MotionEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import app.pokepoke.core.Point
import app.pokepoke.core.TouchGesture
import app.pokepoke.core.TouchRegion
import app.pokepoke.core.TouchTool
import app.pokepoke.core.SelfTouch
import androidx.compose.animation.core.tween
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.max
import kotlin.math.min

/* ---------------------------------------------------------------- haptics */

/** Distinct vibration per tool and gesture. Falls back to plain short buzzes on devices without amplitude control. */
class TouchHaptics(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
    private val amplitude = vibrator?.hasAmplitudeControl() == true

    /** Finger lands on the image. */
    fun press(tool: TouchTool) = when (tool) {
        TouchTool.HAND -> play(longArrayOf(0, 12), intArrayOf(0, 70))
        TouchTool.FEATHER -> play(longArrayOf(0, 6, 40, 6), intArrayOf(0, 30, 0, 24))
        TouchTool.SOFT_WHIP -> Unit   // the strike lands on release
        TouchTool.PINCH -> play(longArrayOf(0, 14), intArrayOf(0, 110))
        TouchTool.LICK -> Unit
    }

    /** A feather brushing across the skin: tiny ticks as it travels. */
    fun featherTick() = play(longArrayOf(0, 5), intArrayOf(0, 22))

    /** The gesture was recognised (finger lifted). */
    fun gesture(tool: TouchTool, gesture: TouchGesture) {
        when {
            gesture == TouchGesture.KISS -> play(longArrayOf(0, 26, 110, 38), intArrayOf(0, 170, 0, 255))   // heartbeat
            tool == TouchTool.SOFT_WHIP -> when (gesture) {
                TouchGesture.HOLD -> play(longArrayOf(0, 70, 70, 18), intArrayOf(0, 255, 0, 90))
                TouchGesture.STROKE -> play(longArrayOf(0, 18, 0, 44, 60, 16), intArrayOf(0, 120, 0, 255, 0, 80))
                else -> play(longArrayOf(0, 34, 60, 14), intArrayOf(0, 255, 0, 80))   // strike + rebound
            }
            tool == TouchTool.PINCH -> when (gesture) {
                TouchGesture.SQUEEZE -> play(longArrayOf(0, 22, 60, 22), intArrayOf(0, 210, 0, 210))
                TouchGesture.HOLD -> play(longArrayOf(0, 40), intArrayOf(0, 140))
                else -> play(longArrayOf(0, 16, 50, 16), intArrayOf(0, 150, 0, 120))
            }
            tool == TouchTool.FEATHER -> play(longArrayOf(0, 6, 36, 6, 36, 6), intArrayOf(0, 28, 0, 22, 0, 16))
            else -> play(longArrayOf(0, 18), intArrayOf(0, if (gesture == TouchGesture.HOLD) 120 else 90))
        }
    }

    private fun play(timings: LongArray, amplitudes: IntArray) {
        val target = vibrator ?: return
        if (!target.hasVibrator()) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                target.vibrate(
                    if (amplitude) VibrationEffect.createWaveform(timings, amplitudes, -1)
                    else VibrationEffect.createWaveform(timings, -1),
                )
            } else {
                @Suppress("DEPRECATION")
                target.vibrate(timings, -1)
            }
        }
    }
}

/* ---------------------------------------------------------------- two-finger pinch */

/** Tracks the first two fingers of a contact to tell a real squeeze (fingers closing) from two separate touches. */
class PinchPair {
    private var firstId = -1
    private var secondId = -1
    var startSpacingMm = 0.0
        private set
    var currentSpacingMm = 0.0
        private set
    private var minSpacingMm = 0.0
    /** Midpoint of the two fingers when the second one landed, in surface pixels. */
    var startMidpoint: Offset? = null
        private set
    var currentMidpoint: Offset? = null
        private set
    var startSpacingPx = 0f
        private set

    val active: Boolean get() = startMidpoint != null

    /** Closed by at least 8 mm and to 60% or less of where the fingers started. */
    val squeezed: Boolean
        get() = active && startSpacingMm - minSpacingMm >= 8.0 && minSpacingMm <= startSpacingMm * .6

    /** 0 = fingers where they started, 1 = fully closed. */
    val closure: Float
        get() = if (!active || startSpacingMm <= 0.0) 0f
        else (1.0 - currentSpacingMm / startSpacingMm).toFloat().coerceIn(0f, 1f)

    fun reset() {
        firstId = -1
        secondId = -1
        startSpacingMm = 0.0
        currentSpacingMm = 0.0
        minSpacingMm = 0.0
        startMidpoint = null
        currentMidpoint = null
        startSpacingPx = 0f
    }

    fun sample(event: MotionEvent, xDpi: Float, yDpi: Float) {
        if (event.pointerCount >= 2 && firstId == -1) {
            firstId = event.getPointerId(0)
            secondId = event.getPointerId(1)
        }
        val a = event.findPointerIndex(firstId)
        val b = event.findPointerIndex(secondId)
        if (a < 0 || b < 0) return
        val ax = event.getX(a)
        val ay = event.getY(a)
        val bx = event.getX(b)
        val by = event.getY(b)
        val mm = hypot((ax - bx) * 25.4 / xDpi, (ay - by) * 25.4 / yDpi)
        val mid = Offset((ax + bx) / 2, (ay + by) / 2)
        if (startMidpoint == null) {
            startMidpoint = mid
            startSpacingMm = mm
            minSpacingMm = mm
            startSpacingPx = hypot(ax - bx, ay - by)
        }
        currentSpacingMm = mm
        minSpacingMm = min(minSpacingMm, mm)
        currentMidpoint = mid
    }
}

/* ---------------------------------------------------------------- region deformation */

/**
 * Jelly deformation of the touch image, limited to the painted regions. The image is drawn as a bitmap mesh;
 * only vertices inside a region (with a softened edge) move, pulled toward where the fingers squeeze and
 * dragged along with them, and spring back with a little overshoot on release.
 */
class TouchDeformation {
    /** Where the squeeze centres, in surface pixels. */
    var anchor by mutableStateOf<Offset?>(null)
        private set
    /** Current finger (or two-finger midpoint) position, in surface pixels. */
    var finger by mutableStateOf(Offset.Zero)
        private set
    var squeeze by mutableFloatStateOf(0f)
        private set
    var radius by mutableFloatStateOf(0f)
        private set
    val strength = Animatable(0f)

    private var maskKey: Any? = null
    private var mask = FloatArray(0)

    fun begin(point: Offset, radiusPx: Float, baseSqueeze: Float) {
        anchor = point
        finger = point
        radius = radiusPx
        squeeze = baseSqueeze
    }

    fun move(point: Offset, squeezeAmount: Float = squeeze, radiusPx: Float = radius) {
        finger = point
        squeeze = squeezeAmount
        radius = radiusPx
    }

    /** Re-centre on a two-finger squeeze that started after the first finger landed. */
    fun recenter(point: Offset) {
        anchor = point
        finger = point
    }

    suspend fun press() = strength.animateTo(1f, spring(dampingRatio = .8f, stiffness = Spring.StiffnessMedium))

    suspend fun playSelfTouch(point: Offset, radiusPx: Float, action: SelfTouch, onContact: () -> Unit) {
        val pinch = action.action == SelfTouch.Action.PINCH
        val pressure = action.intensity.pressure
        val pace = action.speed.pace
        val range = radiusPx * (.92f + .08f * pressure)
        // Keep the maximum compression below 1 so the mesh never turns inside out.
        val baseSqueeze = (if (pinch) .59f else .17f) * pressure
        strength.snapTo(0f)
        begin(point, range, baseSqueeze)
        try {
            strength.animateTo(1f, tween(((if (pinch) 325 else 190) * pace).toInt()))
            onContact()
            val sweep = Animatable(0f)
            sweep.animateTo(
                1f,
                tween(((if (pinch) 835 else 1_235) * pace).toInt(), easing = LinearEasing),
            ) {
                if (pinch) {
                    val phase = (4 * PI * value).toFloat()
                    val rub = Offset(sin(phase) * .13f, (1f - cos(phase)) * .07f) * (range * pressure)
                    move(point + rub, baseSqueeze * (.89f + .11f * cos(phase)))
                } else {
                    move(point + strokeOffset(value, range, pressure))
                }
            }
            strength.animateTo(0f, tween(((if (pinch) 495 else 345) * pace).toInt()))
        } finally {
            anchor = null
        }
    }

    private fun strokeOffset(progress: Float, range: Float, pressure: Float): Offset {
        val phase = (4 * PI * progress).toFloat()
        val sweep = .28f + .31f * pressure
        return Offset(sin(phase) * sweep, sin(phase * 2f) * .14f) * range
    }

    /** A whip strike: an instant dent that wobbles back, quicker and crisper than a pinch release. */
    suspend fun strike(point: Offset, radiusPx: Float) {
        begin(point, radiusPx, .2f)
        strength.snapTo(1f)
        strength.animateTo(0f, spring(dampingRatio = .3f, stiffness = Spring.StiffnessMedium))
        anchor = null
    }

    suspend fun release() {
        strength.animateTo(0f, spring(dampingRatio = .28f, stiffness = Spring.StiffnessMediumLow))
        anchor = null
    }

    private var cachedVerts = FloatArray(0)

    /** Precomputes the region elasticity mask off the UI thread so switching tools never stutters. */
    fun prepareMask(regions: List<TouchRegion>, boundsWidth: Float, boundsHeight: Float) {
        if (boundsWidth <= 0f || boundsHeight <= 0f) return
        val columns = MESH_COLUMNS
        val rows = max(8, (columns * boundsHeight / boundsWidth).toInt())
        ensureMask(regions, columns, rows)
    }

    fun DrawScope.drawDeformed(bitmap: Bitmap, bounds: Rect, regions: List<TouchRegion>, paint: Paint) {
        val columns = MESH_COLUMNS
        val rows = max(8, (columns * bounds.height / bounds.width).toInt())
        ensureMask(regions, columns, rows)
        val needed = (columns + 1) * (rows + 1) * 2
        if (cachedVerts.size != needed) cachedVerts = FloatArray(needed)
        val verts = cachedVerts
        val center = anchor
        val s = strength.value
        val r = radius
        val drag = finger - (center ?: Offset.Zero)
        val localMask = mask
        var k = 0
        for (j in 0..rows) {
            val y = bounds.top + bounds.height * j / rows
            for (i in 0..columns) {
                var x = bounds.left + bounds.width * i / columns
                var yy = y
                val weight = localMask.getOrElse(j * (columns + 1) + i) { 0f }
                if (center != null && weight > 0f && s != 0f && r > 0f) {
                    val dx = x - center.x
                    val dy = yy - center.y
                    val d = hypot(dx, dy) / r
                    if (d < 1f) {
                        val falloff = (1f - d * d).let { it * it }
                        val w = falloff * weight * s
                        x += drag.x * w * .55f - dx * squeeze * w
                        yy += drag.y * w * .55f - dy * squeeze * w
                    }
                }
                verts[k++] = x
                verts[k++] = yy
            }
        }
        drawIntoCanvas { it.nativeCanvas.drawBitmapMesh(bitmap, columns, rows, verts, 0, null, 0, paint) }
    }

    /** 1 inside a painted region, softened over a couple of mesh cells at the edge; 0 elsewhere. */
    @Synchronized
    private fun ensureMask(regions: List<TouchRegion>, columns: Int, rows: Int) {
        val key = Triple(regions, columns, rows)
        if (key == maskKey) return
        val width = columns + 1
        val raw = FloatArray(width * (rows + 1)) { index ->
            val point = Point((index % width).toFloat() / columns, (index / width).toFloat() / rows)
            if (regions.any { it.shape.contains(point) }) 1f else 0f
        }
        var soft = raw
        repeat(2) {
            val next = FloatArray(soft.size)
            for (j in 0..rows) for (i in 0..columns) {
                var sum = 0f
                var count = 0
                for (dj in -1..1) for (di in -1..1) {
                    val ii = i + di
                    val jj = j + dj
                    if (ii in 0..columns && jj in 0..rows) {
                        sum += soft[jj * width + ii]
                        count++
                    }
                }
                next[j * width + i] = sum / count
            }
            soft = next
        }
        // Keep the core of each region fully elastic; only the rim fades.
        mask = FloatArray(raw.size) { if (raw[it] > 0f) max(raw[it] * .6f, soft[it]).coerceAtMost(1f) else soft[it] * .5f }
        maskKey = key
    }

    private companion object {
        const val MESH_COLUMNS = 32
    }
}

/* ---------------------------------------------------------------- skin marks */

/**
 * A mark left on the skin: a whip welt (a feathered streak along the lash) or a pinch blush (a small feathered
 * oval). Points are image-normalized so marks stay put; only points inside painted regions are kept, so marks
 * never land on the background. Marks bloom in softly and fade out over [SKIN_MARK_LIFE_MS].
 */
data class SkinMark(
    val points: List<Offset>,
    val blush: Boolean,
    val strength: Float,
    val bornAtMillis: Long,
    val angleDegrees: Float = 0f,
    val seed: Int = 0,
    val selfPinch: Boolean = false,
)

const val SKIN_MARK_LIFE_MS = 45_000L
const val SKIN_MARK_BLOOM_MS = 280L
const val SKIN_MARK_MAX = 24

fun skinMarkAlphaFactor(bornAtMillis: Long, nowMillis: Long): Float {
    val age = nowMillis - bornAtMillis
    if (age < 0L || age >= SKIN_MARK_LIFE_MS) return 0f
    val bloomT = (age.toFloat() / SKIN_MARK_BLOOM_MS).coerceIn(0f, 1f)
    val bloom = bloomT * bloomT * (3f - 2f * bloomT)
    val life = 1f - age.toFloat() / SKIN_MARK_LIFE_MS
    val fade = life * life * (3f - 2f * life)   // smoothstep: lingers, then eases away
    return bloom * fade
}

/** Samples a welt along [path] (surface px), keeping only the samples that fall inside a region. */
fun weltPoints(path: List<Offset>, bounds: Rect, regions: List<TouchRegion>, stepPx: Float): List<Offset> {
    if (path.isEmpty() || bounds.width <= 0f || bounds.height <= 0f) return emptyList()
    val safeStep = max(stepPx, 1f)
    val samples = mutableListOf(path.first())
    for (index in 1 until path.size) {
        val a = path[index - 1]
        val b = path[index]
        val length = hypot(b.x - a.x, b.y - a.y)
        val steps = (length / safeStep).toInt()
        for (s in 1..steps) samples += a + (b - a) * (s / steps.toFloat())
        if (steps == 0) samples += b
    }
    return samples.map { Offset((it.x - bounds.left) / bounds.width, (it.y - bounds.top) / bounds.height) }
        .filter { point -> regions.any { it.shape.contains(Point(point.x, point.y)) } }
}

/** A short lash streak through [hit]: slanted like a swing, slightly curved with subtle natural angle variation. */
fun lashStreak(hit: Offset, lengthPx: Float, angleDegrees: Float = -28f, bendSign: Float = 1f): List<Offset> {
    val angle = Math.toRadians(angleDegrees.toDouble())
    val dx = (kotlin.math.cos(angle) * lengthPx / 2).toFloat()
    val dy = (kotlin.math.sin(angle) * lengthPx / 2).toFloat()
    val start = Offset(hit.x - dx, hit.y - dy)
    val end = Offset(hit.x + dx, hit.y + dy)
    val bend = Offset(-dy, dx) * (.13f * bendSign)
    return List(11) { i ->
        val t = i / 10f
        val curve = bend * (4f * t * (1f - t))
        start + (end - start) * t + curve
    }
}

/** Builds a pinch blush mark if the hit point lands inside a painted region. */
fun pinchBlushMark(
    hit: Offset,
    bounds: Rect,
    regions: List<TouchRegion>,
    strength: Float,
    bornAtMillis: Long,
    selfPinch: Boolean = false,
): SkinMark? {
    if (bounds.width <= 0f || bounds.height <= 0f) return null
    val normalized = Offset((hit.x - bounds.left) / bounds.width, (hit.y - bounds.top) / bounds.height)
    if (regions.none { it.shape.contains(Point(normalized.x, normalized.y)) }) return null
    val seed = ((hit.x * 13f + hit.y * 29f).toInt() xor (bornAtMillis and 0xFFFF).toInt())
    val angle = ((seed % 50) - 25).toFloat()
    return SkinMark(
        points = listOf(normalized),
        blush = true,
        strength = strength.coerceIn(.55f, 1.25f),
        bornAtMillis = bornAtMillis,
        angleDegrees = angle,
        seed = seed,
        selfPinch = selfPinch,
    )
}

/** Builds a whip welt mark along a drag path (or a slanted lash streak on tap/hold), clamped to painted regions. */
fun whipWeltMark(
    path: List<Offset>,
    bounds: Rect,
    regions: List<TouchRegion>,
    unitPx: Float,
    strength: Float,
    bornAtMillis: Long,
): SkinMark? {
    if (path.isEmpty() || bounds.width <= 0f || bounds.height <= 0f) return null
    val travel = if (path.size >= 2) hypot(path.last().x - path.first().x, path.last().y - path.first().y) else 0f
    val seed = ((path.last().x * 17f + path.last().y * 31f).toInt() xor (bornAtMillis and 0xFFFF).toInt())
    val rawPath = if (travel >= 18f * unitPx) {
        path
    } else {
        val slant = -28f + ((seed % 25) - 12) * 1.1f
        val bendSign = if ((seed and 1) == 0) 1f else -1f
        val length = (54f + 22f * strength) * unitPx
        lashStreak(path.last(), length, slant, bendSign)
    }
    val sampled = weltPoints(rawPath, bounds, regions, max(3.5f * unitPx, 2f))
    if (sampled.isEmpty()) return null
    return SkinMark(
        points = sampled,
        blush = false,
        strength = strength.coerceIn(.65f, 1.35f),
        bornAtMillis = bornAtMillis,
        seed = seed,
    )
}

fun DrawScope.drawSkinMarks(marks: List<SkinMark>, bounds: Rect, nowMillis: Long, unitPx: Float) {
    if (marks.isEmpty() || bounds.width <= 0f || bounds.height <= 0f) return
    marks.forEach { mark ->
        if (mark.points.isEmpty()) return@forEach
        val factor = skinMarkAlphaFactor(mark.bornAtMillis, nowMillis)
        if (factor <= 0f) return@forEach
        if (mark.blush) {
            val center = Offset(
                bounds.left + mark.points.first().x * bounds.width,
                bounds.top + mark.points.first().y * bounds.height,
            )
            val baseRadius = (if (mark.selfPinch) 22f + 6f * mark.strength else 15f + 4f * mark.strength) * unitPx
            val shift = (2.6f * unitPx) * (if ((mark.seed and 1) == 0) 1f else -1f)
            val subCenter = center + Offset(shift, -shift * .55f)
            withTransform({
                rotate(mark.angleDegrees, center)
                scale(1.32f, .92f, center)
            }) {
                // Soft subcutaneous halo blended via Multiply so skin shading shows through.
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0f to Color(0xFFD94A6B).copy(alpha = (.34f * mark.strength * factor).coerceAtMost(.58f)),
                            .55f to Color(0xFFE8738E).copy(alpha = (.16f * mark.strength * factor).coerceAtMost(.30f)),
                            1f to Color.Transparent,
                        ),
                        center = center,
                        radius = baseRadius * 1.18f,
                    ),
                    radius = baseRadius * 1.18f,
                    center = center,
                    blendMode = androidx.compose.ui.graphics.BlendMode.Multiply,
                )
                if (mark.selfPinch) {
                    // A faint warm tint is still visible over dark fabric where Multiply has little contrast.
                    val radius = baseRadius * 1.12f
                    drawCircle(
                        Brush.radialGradient(
                            listOf(Color(0xFFC97686).copy(alpha = .18f * mark.strength * factor), Color.Transparent),
                            center,
                            radius,
                        ),
                        radius,
                        center,
                    )
                }
                // Slightly offset fingertip pressure core for an organic, non-stamped blush.
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0f to Color(0xFFC63656).copy(alpha = (.26f * mark.strength * factor).coerceAtMost(.46f)),
                            .65f to Color(0xFFE36480).copy(alpha = (.10f * mark.strength * factor).coerceAtMost(.20f)),
                            1f to Color.Transparent,
                        ),
                        center = subCenter,
                        radius = baseRadius * .72f,
                    ),
                    radius = baseRadius * .72f,
                    center = subCenter,
                    blendMode = androidx.compose.ui.graphics.BlendMode.Multiply,
                )
            }
        } else {
            // Two-pass welt: wide flushed swelling first, then a thinner crimson lash core on top.
            val n = mark.points.size
            val centers = List(n) { index ->
                val point = mark.points[index]
                Offset(bounds.left + point.x * bounds.width, bounds.top + point.y * bounds.height)
            }
            centers.forEachIndexed { index, center ->
                val taper = if (n <= 2) 1f else (1f - kotlin.math.abs(index / (n - 1f) - .5f) * 2f).let { .38f + .62f * it }
                val haloRadius = (7.2f + 3.2f * mark.strength) * unitPx * taper
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0f to Color(0xFFD94B68).copy(alpha = (.20f * mark.strength * factor).coerceAtMost(.36f)),
                            .6f to Color(0xFFE87890).copy(alpha = (.09f * mark.strength * factor).coerceAtMost(.18f)),
                            1f to Color.Transparent,
                        ),
                        center = center,
                        radius = haloRadius,
                    ),
                    radius = haloRadius,
                    center = center,
                    blendMode = androidx.compose.ui.graphics.BlendMode.Multiply,
                )
            }
            centers.forEachIndexed { index, center ->
                val taper = if (n <= 2) 1f else (1f - kotlin.math.abs(index / (n - 1f) - .5f) * 2f).let { .30f + .70f * it }
                val coreRadius = (2.8f + 1.5f * mark.strength) * unitPx * taper
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = arrayOf(
                            0f to Color(0xFFB52240).copy(alpha = (.28f * mark.strength * factor).coerceAtMost(.46f)),
                            .55f to Color(0xFFCF3A58).copy(alpha = (.13f * mark.strength * factor).coerceAtMost(.24f)),
                            1f to Color.Transparent,
                        ),
                        center = center,
                        radius = coreRadius,
                    ),
                    radius = coreRadius,
                    center = center,
                    blendMode = androidx.compose.ui.graphics.BlendMode.Multiply,
                )
            }
        }
    }
}
