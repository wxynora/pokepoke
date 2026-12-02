package app.pokepoke.ui.touch

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.ceil
import kotlin.math.sqrt

internal const val WET_TRAIL_LIFE_MS = 17_500L

/** A transparent material follows the hand while down, then separate runs grow down from the wet path. */
internal class TouchWetTrail {
    private class Stroke(val start: Offset) {
        val passes = mutableListOf(WetCurve(Path().apply { moveTo(start.x, start.y) }))
        var last = start
        var direction = Offset.Zero
        var passLength = 0f
        var count = 1
        var releasedAt: Long? = null
        var runoffs: List<Runoff>? = null
    }

    private data class Runoff(
        val curve: WetCurve,
        val delayMillis: Long,
        val travelMillis: Long,
        val amount: Float,
    )

    private val strokes = ArrayDeque<Stroke>()
    private var active: Stroke? = null
    private var now = 0L
    private var revision by mutableIntStateOf(0)
    var visible by mutableStateOf(false)
        private set
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val location = FloatArray(2)

    fun begin(point: Offset) {
        cancel()
        active = Stroke(point).also(strokes::addLast)
        if (strokes.size > 16) strokes.removeFirst()
        changed()
    }

    fun move(point: Offset) {
        val stroke = active ?: return
        val travel = point - stroke.last
        val squared = travel.getDistanceSquared()
        if (squared < 4f) return
        if (stroke.count >= 768) {
            end(SystemClock.elapsedRealtime())
            begin(stroke.last)
            move(point)
            return
        }
        val dot = travel.x * stroke.direction.x + travel.y * stroke.direction.y
        if (stroke.passLength >= 24f && dot < 0f &&
            dot * dot > .6f * squared * stroke.direction.getDistanceSquared() &&
            stroke.passes.size < 12
        ) {
            // A deliberate return pass deposits more water over the earlier one.
            val origin = stroke.last
            stroke.passes += WetCurve(Path().apply { moveTo(origin.x, origin.y) })
            stroke.passLength = 0f
        }
        stroke.passes.last().append(point)
        stroke.direction = travel
        stroke.passLength += sqrt(squared)
        stroke.last = point
        stroke.count++
        changed()
    }

    fun end(at: Long) {
        val stroke = active ?: return
        stroke.releasedAt = at
        active = null
        tick(at)
    }

    fun cancel() {
        val contact = active ?: return
        strokes.remove(contact)
        active = null
        changed()
    }

    fun clear() {
        active = null
        strokes.clear()
        changed()
    }

    fun tick(at: Long) {
        now = at
        if (strokes.any { it.releasedAt != null }) {
            strokes.removeAll { it.releasedAt?.let { released -> now - released >= WET_TRAIL_LIFE_MS } == true }
            changed()
        }
    }

    fun frameDelayMillis(): Long = if (strokes.any { stroke ->
            stroke.count > 1 && stroke.releasedAt?.let { now - it < 2_500L } == true
        }) 34L else 100L

    private fun changed() {
        visible = strokes.isNotEmpty()
        revision++
    }

    fun DrawScope.drawWetTrail(material: Bitmap) {
        @Suppress("UNUSED_VARIABLE")
        val frame = revision
        drawIntoCanvas { target ->
            val canvas = target.nativeCanvas
            for (stroke in strokes) {
                val releasedAt = stroke.releasedAt
                val age = if (releasedAt == null) 0L else (now - releasedAt).coerceAtLeast(0L)
                val wetness = 1f - ease(age / WET_TRAIL_LIFE_MS.toFloat())
                paint.alpha = (wetness * 255f).toInt()
                if (stroke.count == 1) {
                    drawSpot(canvas, stroke.start, density, wetness)
                } else {
                    stroke.passes.forEach { it.draw(canvas, material, density, paint) }
                }
                if (releasedAt == null) continue
                val runoffs = stroke.runoffs ?: createRunoffs(stroke, density).also { stroke.runoffs = it }
                for (runoff in runoffs) {
                    val progress = ((age - runoff.delayMillis) / runoff.travelMillis.toFloat()).coerceIn(0f, 1f)
                    if (progress <= 0f) continue
                    paint.alpha = (wetness * runoff.amount * 255f).toInt()
                    runoff.curve.draw(canvas, material, density, paint, progress * progress * (1.5f - .5f * progress))
                }
            }
        }
    }

    private fun drawSpot(canvas: Canvas, point: Offset, density: Float, amount: Float) {
        paint.color = 0xFF695651.toInt()
        paint.alpha = (21 * amount).toInt()
        canvas.drawOval(point.x - 2.1f * density, point.y - 1.5f * density,
            point.x + 2.1f * density, point.y + 1.5f * density, paint)
        paint.color = 0xFFFFF9F3.toInt()
        paint.alpha = (72 * amount).toInt()
        canvas.drawOval(point.x - .92f * density, point.y - .85f * density,
            point.x - .14f * density, point.y - .36f * density, paint)
    }

    private fun createRunoffs(stroke: Stroke, density: Float): List<Runoff> {
        val path = stroke.passes.maxByOrNull { it.length } ?: return emptyList()
        val length = path.length
        val sites = when ((length / (34f * density)).toInt()) {
            0 -> return emptyList()
            1 -> listOf(.55f)
            2 -> listOf(.28f, .62f)
            else -> listOf(.231f, .55f, .757f)
        }
        return sites.mapIndexedNotNull { index, fraction ->
            if (!path.positionAt(length * fraction, location)) return@mapIndexedNotNull null
            val x = location[0]
            val y = location[1]
            val central = index == sites.size / 2
            val fall = (length * if (central) .34f else if (index == 0) .17f else .23f)
                .coerceIn(8f * density, 55f * density)
            val drift = fall * if (central) .08f else -.09f
            val followGravity = Path().apply {
                moveTo(x, y + .55f * density)
                cubicTo(x + drift * .13f, y + fall * .28f, x + drift * .66f, y + fall * .64f, x + drift, y + fall)
            }
            Runoff(
                WetCurve(followGravity, running = true),
                delayMillis = if (central) 170L else 330L + index * 180L,
                travelMillis = if (central) 1_550L else 1_240L + index * 100L,
                amount = if (central) .94f else .76f,
            )
        }
    }
}

/** A small cached two-edge mesh maps the same transparent material over the path on any photo. */
private class WetCurve(private val path: Path, private val running: Boolean = false) {
    private val measure = PathMeasure()
    private var measured = false
    private var mesh: FloatArray? = null
    private var meshDensity = 0f
    private var growing = FloatArray(0)
    private val point = FloatArray(2)
    private val tangent = FloatArray(2)

    val length: Float
        get() {
            measureIfNeeded()
            return measure.length
        }

    fun append(point: Offset) {
        path.lineTo(point.x, point.y)
        measured = false
        mesh = null
    }

    fun positionAt(distance: Float, position: FloatArray): Boolean {
        measureIfNeeded()
        return measure.getPosTan(distance, position, null)
    }

    private fun measureIfNeeded() {
        if (measured) return
        measure.setPath(path, false)
        measured = true
    }

    private fun vertices(density: Float): FloatArray {
        val cached = mesh
        if (cached != null && meshDensity == density) return cached
        val length = length
        val rows = ceil(length / (2.8f * density)).toInt().coerceIn(3, 196)
        val result = FloatArray((rows + 1) * 4)
        val halfWidth = (if (running) 2.55f else 2.95f) * density
        for (row in 0..rows) {
            val fraction = row.toFloat() / rows
            measure.getPosTan(length * fraction, point, tangent)
            val radius = halfWidth * widthAt(fraction, running)
            val nx = tangent[1] * radius
            val ny = -tangent[0] * radius
            val i = row * 4
            result[i] = point[0] - nx
            result[i + 1] = point[1] - ny
            result[i + 2] = point[0] + nx
            result[i + 3] = point[1] + ny
        }
        meshDensity = density
        mesh = result
        return result
    }

    fun draw(canvas: Canvas, material: Bitmap, density: Float, paint: Paint, reveal: Float = 1f) {
        if (length <= 0f || paint.alpha == 0) return
        val vertices = vertices(density)
        val rows = vertices.size / 4 - 1
        val displayed = if (reveal < 1f) clipAt(vertices, rows, reveal) else vertices
        canvas.drawBitmapMesh(material, 1, rows, displayed, 0, null, 0, paint)
    }

    /** Unreached rows are folded to the moving tip, leaving earlier highlights in place. */
    private fun clipAt(vertices: FloatArray, rows: Int, reveal: Float): FloatArray {
        if (growing.size != vertices.size) growing = FloatArray(vertices.size)
        val head = reveal * rows
        val complete = head.toInt()
        val edge = complete * 4
        val next = edge + 4
        val t = head - complete
        val x = (vertices[edge] + vertices[edge + 2]) * .5f * (1f - t) +
            (vertices[next] + vertices[next + 2]) * .5f * t
        val y = (vertices[edge + 1] + vertices[edge + 3]) * .5f * (1f - t) +
            (vertices[next + 1] + vertices[next + 3]) * .5f * t
        vertices.copyInto(growing, endIndex = next)
        for (row in complete + 1..rows) {
            val i = row * 4
            growing[i] = x
            growing[i + 1] = y
            growing[i + 2] = x
            growing[i + 3] = y
        }
        return growing
    }
}

private val GestureWidths = floatArrayOf(.71f, 1.11f, .94f, 1.38f, 1.06f, .64f)
private val GesturePositions = floatArrayOf(0f, .17f, .34f, .56f, .78f, 1f)

private fun widthAt(t: Float, running: Boolean): Float {
    if (running) return 1.08f - .61f * ease(t)
    val index = (GesturePositions.indexOfFirst { it > t } - 1).let {
        if (it < 0) GestureWidths.lastIndex - 1 else it
    }
    val x = (t - GesturePositions[index]) / (GesturePositions[index + 1] - GesturePositions[index])
    return GestureWidths[index] + (GestureWidths[index + 1] - GestureWidths[index]) * ease(x)
}

private fun ease(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
