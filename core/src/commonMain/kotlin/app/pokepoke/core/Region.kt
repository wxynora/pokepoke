package app.pokepoke.core

/** A named, painted part of the touch image ("left cheek", "hand" …). */
data class TouchRegion(val name: String, val shape: TouchShape)

sealed interface TouchShape {
    fun contains(point: Point): Boolean

    /** Rough centre (normalized image coordinates), used for the on-image label. */
    fun labelPoint(): Point

    data class Rectangle(val bounds: Box) : TouchShape {
        override fun contains(point: Point): Boolean = bounds.contains(point)
        override fun labelPoint(): Point = bounds.center
    }

    data class Paint(val strokes: List<TouchStroke>) : TouchShape {
        override fun contains(point: Point): Boolean = strokes.any { it.contains(point) }
        override fun labelPoint(): Point {
            val points = strokes.flatMap { it.points }
            if (points.isEmpty()) return Point(.5f, .5f)
            return Point(points.map { it.x }.average().toFloat(), points.map { it.y }.average().toFloat())
        }
    }
}

/**
 * One brush stroke. Points and the brush radius are fractions of the uncropped image's displayed width and height,
 * so the brush is an ellipse in normalized space (a circle on screen).
 */
data class TouchStroke(val points: List<Point>, val radius: Point) {
    fun contains(point: Point): Boolean {
        if (points.isEmpty()) return false
        fun relativeTo(sample: Point) = Point((point.x - sample.x) / radius.x, (point.y - sample.y) / radius.y)

        var previous = relativeTo(points.first())
        if (previous.distanceSquared() <= 1f) return true
        for (index in 1 until points.size) {
            val current = relativeTo(points[index])
            val segment = current - previous
            val lengthSquared = segment.distanceSquared()
            if (lengthSquared > 0f) {
                val projection = (-(previous.x * segment.x + previous.y * segment.y) / lengthSquared).coerceIn(0f, 1f)
                if ((previous + segment * projection).distanceSquared() <= 1f) return true
            }
            previous = current
        }
        return false
    }
}

/** The topmost (last painted) region under a point, if any. */
fun List<TouchRegion>.regionNameAt(point: Point): String? = lastOrNull { it.shape.contains(point) }?.name
