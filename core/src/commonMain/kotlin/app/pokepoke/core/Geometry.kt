package app.pokepoke.core

import kotlin.math.sqrt

/** A 2D point. Inside the core, image points are normalized: (0, 0) is the image's top-left, (1, 1) its bottom-right. */
data class Point(val x: Float, val y: Float) {
    operator fun plus(other: Point) = Point(x + other.x, y + other.y)
    operator fun minus(other: Point) = Point(x - other.x, y - other.y)
    operator fun times(factor: Float) = Point(x * factor, y * factor)
    fun distanceSquared(): Float = x * x + y * y
    fun distance(): Float = sqrt(distanceSquared())
    fun bounded(): Point = Point(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))

    companion object {
        val Zero = Point(0f, 0f)
    }
}

/** An axis-aligned box. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val center: Point get() = Point((left + right) / 2, (top + bottom) / 2)

    fun contains(point: Point): Boolean = point.x in left..right && point.y in top..bottom

    /** Screen point -> normalized point inside this box. */
    fun normalize(point: Point) = Point((point.x - left) / width, (point.y - top) / height)

    /** Normalized point -> screen point inside this box. */
    fun denormalize(point: Point) = Point(left + point.x * width, top + point.y * height)

    companion object {
        /** Where an image of the given size lands when it covers (center-crops into) a surface. */
        fun cover(surfaceWidth: Float, surfaceHeight: Float, imageWidth: Int?, imageHeight: Int?): Box {
            if (imageWidth == null || imageHeight == null || imageWidth <= 0 || imageHeight <= 0) {
                return Box(0f, 0f, surfaceWidth, surfaceHeight)
            }
            val scale = maxOf(surfaceWidth / imageWidth, surfaceHeight / imageHeight)
            val width = imageWidth * scale
            val height = imageHeight * scale
            val left = (surfaceWidth - width) / 2
            val top = (surfaceHeight - height) / 2
            return Box(left, top, left + width, top + height)
        }
    }
}
