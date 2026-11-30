package app.pokepoke.ui.touch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pokepoke.ui.GlassTextButton
import app.pokepoke.ui.Ink
import app.pokepoke.ui.Pink
import app.pokepoke.ui.leaning
import kotlin.math.max
import kotlin.math.roundToInt

/** Full-screen crop: drag to move, pinch to zoom; the crop is exactly what fills the screen. */
@Composable
fun ImageCrop(
    bitmap: Bitmap,
    saving: Boolean,
    error: String?,
    onCancel: () -> Unit,
    onConfirm: (IntRect) -> Unit,
) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    var viewport by remember(bitmap) { mutableStateOf(IntSize.Zero) }
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }

    fun sourceRect(): IntRect {
        val crop = cropSourceRect(bitmap.width, bitmap.height, viewport.width, viewport.height, zoom, offset)
        val left = crop.left.roundToInt().coerceIn(0, bitmap.width - 1)
        val top = crop.top.roundToInt().coerceIn(0, bitmap.height - 1)
        return IntRect(left, top, crop.right.roundToInt().coerceIn(left + 1, bitmap.width), crop.bottom.roundToInt().coerceIn(top + 1, bitmap.height))
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF19121D))) {
        Canvas(
            Modifier.fillMaxSize()
                .onSizeChanged { size ->
                    viewport = size
                    offset = constrainCropOffset(offset, zoom, bitmap.width, bitmap.height, size)
                }
                .pointerInput(bitmap, viewport, saving) {
                    if (!saving && viewport.width > 0 && viewport.height > 0) {
                        detectTransformGestures { centroid, pan, scale, _ ->
                            val nextZoom = (zoom * scale).coerceIn(1f, maxOf(bitmap.width, bitmap.height).toFloat())
                            val change = nextZoom / zoom
                            val pivot = centroid - Offset(viewport.width / 2f, viewport.height / 2f)
                            offset = constrainCropOffset(offset * change + pivot * (1f - change) + pan, nextZoom, bitmap.width, bitmap.height, viewport)
                            zoom = nextZoom
                        }
                    }
                },
        ) {
            if (viewport.width > 0 && viewport.height > 0) {
                val crop = sourceRect()
                drawImage(
                    image = image,
                    srcOffset = IntOffset(crop.left, crop.top),
                    srcSize = IntSize(crop.width, crop.height),
                    dstSize = viewport,
                    filterQuality = FilterQuality.High,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .8f), Color.Transparent)))
                .statusBarsPadding().displayCutoutPadding().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassTextButton("取消", onCancel, enabled = !saving)
            Text("裁剪图片", style = app.pokepoke.ui.display(16.sp, Ink, 3.sp))
            GlassTextButton(if (saving) "保存中…" else "使用", { onConfirm(sourceRect()) }, enabled = !saving && viewport.width > 0, color = Pink)
        }
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .78f))))
                .navigationBarsPadding().displayCutoutPadding().padding(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(error ?: "拖动调整位置，双指缩放", style = leaning(13.sp, Ink.copy(alpha = .8f)))
        }
    }
}

private data class CropRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

private fun cropSourceRect(imageWidth: Int, imageHeight: Int, viewportWidth: Int, viewportHeight: Int, zoom: Float, offset: Offset): CropRect {
    val scale = max(viewportWidth.toFloat() / imageWidth, viewportHeight.toFloat() / imageHeight) * zoom.coerceAtLeast(1f)
    val cropWidth = (viewportWidth / scale).coerceAtMost(imageWidth.toFloat())
    val cropHeight = (viewportHeight / scale).coerceAtMost(imageHeight.toFloat())
    val centerX = (imageWidth / 2f - offset.x / scale).coerceIn(cropWidth / 2, imageWidth - cropWidth / 2)
    val centerY = (imageHeight / 2f - offset.y / scale).coerceIn(cropHeight / 2, imageHeight - cropHeight / 2)
    return CropRect(centerX - cropWidth / 2, centerY - cropHeight / 2, centerX + cropWidth / 2, centerY + cropHeight / 2)
}

private fun constrainCropOffset(offset: Offset, zoom: Float, imageWidth: Int, imageHeight: Int, viewport: IntSize): Offset {
    if (viewport.width <= 0 || viewport.height <= 0) return Offset.Zero
    val scale = max(viewport.width.toFloat() / imageWidth, viewport.height.toFloat() / imageHeight) * zoom.coerceAtLeast(1f)
    val maxX = max(0f, (imageWidth * scale - viewport.width) / 2f)
    val maxY = max(0f, (imageHeight * scale - viewport.height) / 2f)
    return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
}

/** Decodes a picked image in software, long edge at most 2400 px. */
fun decodePickedImage(context: Context, uri: Uri): Bitmap {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = max(info.size.width, info.size.height)
            if (longest > 2400) {
                val scale = 2400f / longest
                decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
            }
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(requireNotNull(it), null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "not an image" }
    var sample = 1
    while (max(bounds.outWidth / sample, bounds.outHeight / sample) > 2400) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
    return context.contentResolver.openInputStream(uri).use { requireNotNull(BitmapFactory.decodeStream(requireNotNull(it), null, options)) }
}

/** Decodes a saved image no larger than needed for a screen (or a thumbnail). */
fun decodeSampled(path: String, maxEdge: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxEdge * 2) sample *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
}
