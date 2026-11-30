package app.pokepoke.data

import android.content.Context
import android.graphics.Bitmap
import app.pokepoke.core.Box
import app.pokepoke.core.HeatMark
import app.pokepoke.core.MAX_HEAT_MARKS
import app.pokepoke.core.Point
import app.pokepoke.core.TouchRegion
import app.pokepoke.core.TouchShape
import app.pokepoke.core.TouchStroke
import app.pokepoke.core.newId
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** One saved touch image (a crop the player made), each with its own painted regions. */
data class TouchImage(val id: String, val path: String)

/** Touch images, their regions and where they were touched. Everything stays in this app's private storage. */
class TouchStore(private val context: Context) {
    private val preferences = context.getSharedPreferences("touch_images", Context.MODE_PRIVATE)
    private val heat = context.getSharedPreferences("touch_heat", Context.MODE_PRIVATE)
    private val heatCache = mutableMapOf<String, List<HeatMark>>()

    val images: List<TouchImage>
        get() {
            val array = runCatching { JSONArray(preferences.getString(IMAGES, "[]") ?: "[]") }.getOrElse { JSONArray() }
            return List(array.length()) { index ->
                val item = array.getJSONObject(index)
                TouchImage(item.getString("id"), item.getString("path"))
            }.filter { File(it.path).exists() }
        }

    val currentId: String?
        get() = preferences.getString(CURRENT, null)?.takeIf { id -> images.any { it.id == id } } ?: images.firstOrNull()?.id

    fun select(id: String) {
        preferences.edit().putString(CURRENT, id).apply()
    }

    fun loadRegions(imageId: String?): List<TouchRegion> {
        if (imageId == null) return emptyList()
        val serialized = runCatching { JSONArray(preferences.getString(regionKey(imageId), "[]") ?: "[]") }.getOrElse { JSONArray() }
        return List(serialized.length()) { index ->
            val region = serialized.getJSONObject(index)
            val strokes = region.optJSONArray("strokes")
            val shape = if (strokes == null) {
                TouchShape.Rectangle(Box(
                    region.getDouble("left").toFloat(), region.getDouble("top").toFloat(),
                    region.getDouble("right").toFloat(), region.getDouble("bottom").toFloat(),
                ))
            } else {
                TouchShape.Paint(List(strokes.length()) { strokeIndex ->
                    val stroke = strokes.getJSONObject(strokeIndex)
                    val points = stroke.getJSONArray("points")
                    TouchStroke(
                        points = List(points.length()) { points.getJSONArray(it).toPoint() },
                        radius = stroke.getJSONArray("radius").toPoint(),
                    )
                })
            }
            TouchRegion(region.getString("name"), shape)
        }
    }

    fun saveRegions(imageId: String, regions: List<TouchRegion>) {
        val serialized = JSONArray()
        regions.forEach { region ->
            serialized.put(JSONObject().apply {
                put("name", region.name)
                when (val shape = region.shape) {
                    is TouchShape.Rectangle -> {
                        put("left", shape.bounds.left.toDouble())
                        put("top", shape.bounds.top.toDouble())
                        put("right", shape.bounds.right.toDouble())
                        put("bottom", shape.bounds.bottom.toDouble())
                    }
                    is TouchShape.Paint -> put("strokes", JSONArray().apply {
                        shape.strokes.forEach { stroke ->
                            put(JSONObject().apply {
                                put("radius", stroke.radius.toJson())
                                put("points", JSONArray().apply { stroke.points.forEach { put(it.toJson()) } })
                            })
                        }
                    })
                }
            })
        }
        preferences.edit().putString(regionKey(imageId), serialized.toString()).apply()
    }

    /** Saves a crop of [bitmap] as a new image (no regions yet) and makes it current. */
    fun addImageCrop(bitmap: Bitmap, left: Int, top: Int, width: Int, height: Int): TouchImage {
        val crop = Bitmap.createBitmap(bitmap, left, top, width, height)
        try {
            val dir = File(context.filesDir, "touch").apply { mkdirs() }
            val file = File.createTempFile("image-", ".png", dir)
            try {
                file.outputStream().use { stream ->
                    if (!crop.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw IOException("could not save image")
                }
                val entry = TouchImage("img-${newId()}", file.absolutePath)
                if (!preferences.edit().putString(IMAGES, serialize(images + entry)).putString(CURRENT, entry.id).commit()) {
                    throw IOException("could not save image")
                }
                return entry
            } catch (error: Exception) {
                file.delete()
                throw error
            }
        } finally {
            if (crop !== bitmap) crop.recycle()
        }
    }

    /** Removes an image together with its regions and heat map. */
    fun deleteImage(imageId: String) {
        val target = images.firstOrNull { it.id == imageId } ?: return
        val editor = preferences.edit()
            .putString(IMAGES, serialize(images.filterNot { it.id == imageId }))
            .remove(regionKey(imageId))
        if (preferences.getString(CURRENT, null) == imageId) editor.remove(CURRENT)
        editor.apply()
        clearHeat(imageId)
        File(target.path).delete()
    }

    private fun serialize(saved: List<TouchImage>): String = JSONArray().apply {
        saved.forEach { put(JSONObject().put("id", it.id).put("path", it.path)) }
    }.toString()

    private fun regionKey(imageId: String) = "regions_$imageId"

    /* ------------------------------------------------------------ heat map */

    @Synchronized
    fun loadHeat(imageId: String): List<HeatMark> = heatCache.getOrPut(imageId) {
        val array = runCatching { JSONArray(heat.getString(heatKey(imageId), "[]") ?: "[]") }.getOrNull()
            ?: return@getOrPut emptyList()
        List(array.length()) { index ->
            val item = array.getJSONArray(index)
            HeatMark(Point(item.getDouble(0).toFloat(), item.getDouble(1).toFloat()), item.optString(2), item.optString(3), item.optLong(4))
        }
    }

    @Synchronized
    fun recordHeat(imageId: String, marks: List<HeatMark>) {
        val valid = marks.filter { it.point.x in 0f..1f && it.point.y in 0f..1f }
        if (valid.isEmpty()) return
        val all = (loadHeat(imageId) + valid).takeLast(MAX_HEAT_MARKS)
        val array = JSONArray()
        all.forEach { mark ->
            array.put(JSONArray().put(mark.point.x.toDouble()).put(mark.point.y.toDouble()).put(mark.tool).put(mark.gesture).put(mark.atMillis))
        }
        heatCache[imageId] = all
        heat.edit().putString(heatKey(imageId), array.toString()).apply()
    }

    @Synchronized
    fun clearHeat(imageId: String) {
        heatCache.remove(imageId)
        heat.edit().remove(heatKey(imageId)).apply()
    }

    private fun heatKey(imageId: String) = "marks_$imageId"

    private companion object {
        const val IMAGES = "images"
        const val CURRENT = "current_image"
    }
}

private fun JSONArray.toPoint() = Point(getDouble(0).toFloat(), getDouble(1).toFloat())

private fun Point.toJson() = JSONArray().put(x.toDouble()).put(y.toDouble())
