package app.pokepoke.core

import kotlin.math.exp
import kotlin.math.max

/** One recorded touch on an image (normalized point), kept on the device only. */
data class HeatMark(val point: Point, val tool: String, val gesture: String, val atMillis: Long)

const val MAX_HEAT_MARKS = 4000

/** Touch counts per named region, most touched first. Touches outside every region are left out. */
fun List<HeatMark>.regionRanking(regions: List<TouchRegion>): List<Pair<String, Int>> =
    mapNotNull { regions.regionNameAt(it.point) }
        .groupingBy { it }
        .eachCount()
        .entries
        .sortedByDescending { it.value }
        .map { it.key to it.value }

/** Density grid over the image (Gaussian splats), normalised so the hottest cell is 1. */
fun List<HeatMark>.heatGrid(columns: Int, rows: Int): FloatArray {
    val grid = FloatArray(columns * rows)
    if (isEmpty()) return grid
    val sigma = 3.2f
    val reach = 9
    forEach { mark ->
        val cx = mark.point.x * columns
        val cy = mark.point.y * rows
        val ci = cx.toInt()
        val cj = cy.toInt()
        for (j in max(0, cj - reach)..minOf(rows - 1, cj + reach)) {
            for (i in max(0, ci - reach)..minOf(columns - 1, ci + reach)) {
                val dx = i + .5f - cx
                val dy = j + .5f - cy
                grid[j * columns + i] += exp(-(dx * dx + dy * dy) / (2 * sigma * sigma))
            }
        }
    }
    val peak = grid.maxOrNull()?.takeIf { it > 0f } ?: return grid
    for (index in grid.indices) grid[index] /= peak
    return grid
}
