package app.pokepoke.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pokepoke.R
import app.pokepoke.ui.touch.pressScale
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.vibrancy
import kotlin.random.Random

/*
 * The visual language: square-cornered frosted glass that really blurs what's behind it, warmed with a grey-plum
 * wash; a hairline rose edge with a brighter top highlight and a faint inner rule; fine grain; little four-point
 * stars in the corners; a serif for display text and small right-leaning type for labels.
 */

val GlassWash = Brush.linearGradient(listOf(Color(0xE05C495A), Color(0xE0393140), Color(0xE64A3947)))
/** Lighter wash for glass that already blurs its background, so the frost does the work. */
private val FrostedWash = Brush.linearGradient(listOf(Color(0x8C5C495A), Color(0x99393140), Color(0xA64A3947)))
val GlassEdge = Color(0x99F6E3DA)
val Rose = Color(0xFFF3C8CB)
val Ink = Color(0xFFFFF5F1)
val Pink = Color(0xFFFFC0D9)
val Plum = Color(0xFF391A30)

/** Noto Serif SC (subset, SIL OFL): titles, section names, buttons. */
val DisplaySerif = FontFamily(Font(R.font.noto_serif_sc_medium))

/** Leaning type, as in a handwritten note. */
const val LEAN = -.13f

fun leaning(size: TextUnit, color: Color = Ink, spacing: TextUnit = 0.sp) = TextStyle(
    color = color,
    fontSize = size,
    letterSpacing = spacing,
    textGeometricTransform = TextGeometricTransform(skewX = LEAN),
)

/** Display text: the serif, upright, with a little air between characters. */
fun display(size: TextUnit, color: Color = Ink, spacing: TextUnit = 2.sp) = TextStyle(
    color = color,
    fontSize = size,
    letterSpacing = spacing,
    fontFamily = DisplaySerif,
)

/** The serif, leaning: buttons and small headings. */
fun leaningSerif(size: TextUnit, color: Color = Ink, spacing: TextUnit = 1.sp) =
    leaning(size, color, spacing).copy(fontFamily = DisplaySerif)

val PokeColors = darkColorScheme(
    primary = Color(0xFFF1BBCF),
    onPrimary = Plum,
    primaryContainer = Color(0xFF57334C),
    onPrimaryContainer = Color(0xFFFFDCE8),
    tertiary = Color(0xFFFFD5AD),
    background = Color(0xFF19121D),
    onBackground = Color(0xFFFBEDF2),
    surface = Color(0xFF281D2B),
    onSurface = Color(0xFFF8EDF3),
    surfaceVariant = Color(0xFF3B293D),
    onSurfaceVariant = Color(0xFFDCC8D7),
    outline = Color(0xFFAD8FA6),
    outlineVariant = Color(0xFF503A50),
    error = Color(0xFFFFB4AB),
)

/** What glass panels on this screen blur: the scene behind them (the photo, or the settings backdrop). */
val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

@Composable
fun ProvideGlassBackdrop(backdrop: Backdrop, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalGlassBackdrop provides backdrop, content = content)

/** Fine monochrome grain, tiled over glass so it reads as a material rather than a flat tint. */
private val grain: ImageBitmap by lazy {
    val size = 96
    val random = Random(7)
    val pixels = IntArray(size * size) {
        val v = random.nextInt(256)
        val a = random.nextInt(18, 46)
        (a shl 24) or (v shl 16) or (v shl 8) or v
    }
    Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
}

private val grainBrush by lazy { ShaderBrush(ImageShader(grain, TileMode.Repeated, TileMode.Repeated)) }

/**
 * Glass panel. Blurs whatever [LocalGlassBackdrop] holds behind it (Android 12+; older phones get the denser
 * wash alone), then adds the wash, grain, a hairline edge with a brighter top highlight, a faint inner rule,
 * and the corner stars: a pair top-left and a single one bottom-right.
 */
@Composable
fun Modifier.glassFrame(wash: Brush? = null): Modifier {
    val pair = painterResource(R.drawable.touch_request_corner_pair)
    val single = painterResource(R.drawable.touch_request_corner)
    val backdrop = LocalGlassBackdrop.current
    val base = if (backdrop != null) {
        drawBackdrop(
            backdrop = backdrop,
            shape = { RectangleShape },
            effects = {
                vibrancy()
                blur(22.dp.toPx())
            },
            shadow = null,
            onDrawSurface = { drawRect(wash ?: FrostedWash) },
        )
    } else {
        background(wash ?: GlassWash)
    }
    return base
        .drawWithContent {
            drawRect(grainBrush, alpha = .55f)
            // Top highlight: light catching the upper edge, strongest a little left of centre.
            drawLine(
                Brush.horizontalGradient(
                    0f to Color.Transparent, .35f to Color.White.copy(alpha = .5f), 1f to Color.Transparent,
                    startX = 0f, endX = size.width,
                ),
                Offset(0f, .5f), Offset(size.width, .5f), 1.dp.toPx(),
            )
            // A soft sheen fading down from the top.
            drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = .07f), Color.Transparent), endY = size.height * .45f))
            drawContent()
            // Inner rule, 3 dp in: the doubled hairline gives the edge some thickness.
            val inset = 3.dp.toPx()
            drawRect(
                Color(0x26F6E3DA), Offset(inset, inset), Size(size.width - inset * 2, size.height - inset * 2),
                style = Stroke(.5.dp.toPx()),
            )
            translate(9.dp.toPx(), 8.dp.toPx()) { with(pair) { draw(Size(14.5.dp.toPx(), 13.dp.toPx())) } }
            translate(size.width - 15.dp.toPx(), size.height - 16.dp.toPx()) {
                with(single) { draw(Size(5.dp.toPx(), 8.dp.toPx())) }
            }
        }
        .border(.6.dp, GlassEdge)
}

/** A small four-point star. */
fun DrawScope.drawSpark(center: Offset, radius: Float, color: Color) {
    val k = radius * .28f
    drawPath(Path().apply {
        moveTo(center.x, center.y - radius)
        quadraticTo(center.x + k, center.y - k, center.x + radius, center.y)
        quadraticTo(center.x + k, center.y + k, center.x, center.y + radius)
        quadraticTo(center.x - k, center.y + k, center.x - radius, center.y)
        quadraticTo(center.x - k, center.y - k, center.x, center.y - radius)
        close()
    }, color)
}

/** Text-only button in the leaning serif; 48 dp touch target. */
@Composable
fun GlassTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = Ink.copy(alpha = .75f),
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
            .pressScale(interaction, .92f)
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = leaningSerif(14.sp, if (enabled) color else color.copy(alpha = .35f)),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Compact framed action chip in the same square-glass language as [GlassPill], for secondary/danger actions
 * that should clearly read as tappable buttons without wrapping awkwardly.
 */
@Composable
fun GlassChipButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color = Rose,
    textColor: Color = accent,
    fontSize: TextUnit = 12.sp,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val alpha = if (enabled) 1f else .35f
    Box(
        modifier.heightIn(min = 34.dp)
            .pressScale(interaction, .95f)
            .background(
                Brush.verticalGradient(
                    listOf(
                        accent.copy(alpha = (if (pressed) .22f else .11f) * alpha),
                        accent.copy(alpha = (if (pressed) .11f else .04f) * alpha),
                    ),
                ),
            )
            .border(.6.dp, accent.copy(alpha = (if (pressed) .85f else .52f) * alpha))
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = leaningSerif(fontSize, textColor.copy(alpha = textColor.alpha * alpha), spacing = .6.sp),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Primary action: a small slab of glass with a rose hairline, a brighter top edge, a leading star and
 * leaning serif text. Brightens while pressed.
 */
@Composable
fun GlassPill(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier.pressScale(interaction)
            .background(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = if (pressed) .24f else .13f), Color.White.copy(alpha = if (pressed) .12f else .04f)),
                ),
            )
            .drawWithContent {
                drawContent()
                drawLine(Rose.copy(alpha = if (enabled) .9f else .3f), Offset(0f, .5f), Offset(size.width, .5f), 1.dp.toPx())
            }
            .border(.6.dp, Rose.copy(alpha = if (enabled) .75f else .25f))
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(start = 12.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(9.dp)) { drawSpark(center, size.minDimension / 2, if (enabled) Rose else Rose.copy(alpha = .3f)) }
        Text(label, Modifier.padding(start = 7.dp), style = leaningSerif(14.sp, if (enabled) Ink else Ink.copy(alpha = .4f)))
    }
}

enum class LineIcon { ChevronLeft, ChevronDown, ChevronUp, Palette, Chat, Close, Plus, Heart, Brush, Trash, ArrowUp, Gear }

/**
 * Fine line icons on a 24-unit grid, drawn to sit beside the tool icons: thin strokes, round ends, and a small
 * four-point star as an accent on the header icons.
 */
@Composable
fun LineIconView(icon: LineIcon, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        val w = 1.25f * u
        val stroke = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(x: Float, y: Float) = Offset(x * u, y * u)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float = w) = drawLine(color, p(x1, y1), p(x2, y2), width, StrokeCap.Round)
        fun path(width: Float = w, block: Path.() -> Unit) =
            drawPath(Path().apply(block), color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        fun Path.m(x: Float, y: Float) = moveTo(x * u, y * u)
        fun Path.l(x: Float, y: Float) = lineTo(x * u, y * u)
        fun Path.c(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) = cubicTo(x1 * u, y1 * u, x2 * u, y2 * u, x * u, y * u)
        when (icon) {
            LineIcon.ChevronLeft -> path { m(14.5f, 5.5f); c(12f, 8f, 10f, 10f, 8.5f, 12f); c(10f, 14f, 12f, 16f, 14.5f, 18.5f) }
            LineIcon.ChevronDown -> path { m(6f, 9.5f); l(12f, 15f); l(18f, 9.5f) }
            LineIcon.ChevronUp -> path { m(6f, 14.5f); l(12f, 9f); l(18f, 14.5f) }
            LineIcon.Close -> { line(7f, 7f, 17f, 17f); line(17f, 7f, 7f, 17f) }
            LineIcon.Plus -> { line(12f, 5.5f, 12f, 18.5f); line(5.5f, 12f, 18.5f, 12f) }
            LineIcon.ArrowUp -> { line(12f, 18.5f, 12f, 6f); path { m(7f, 10.5f); l(12f, 5.5f); l(17f, 10.5f) } }
            LineIcon.Heart -> path {
                m(12f, 19.5f); c(12f, 19.5f, 3.5f, 14.6f, 3.5f, 9f); c(3.5f, 6.3f, 5.5f, 4.5f, 7.8f, 4.5f)
                c(9.5f, 4.5f, 11f, 5.4f, 12f, 6.9f); c(13f, 5.4f, 14.5f, 4.5f, 16.2f, 4.5f)
                c(18.5f, 4.5f, 20.5f, 6.3f, 20.5f, 9f); c(20.5f, 14.6f, 12f, 19.5f, 12f, 19.5f); close()
            }
            LineIcon.Chat -> {
                // A soft speech bubble with a hooked tail and a star rising from it.
                path {
                    m(4.5f, 11.5f); c(4.5f, 7.6f, 7.8f, 5.5f, 11.5f, 5.5f); c(15.2f, 5.5f, 18.5f, 7.6f, 18.5f, 11.5f)
                    c(18.5f, 15.4f, 15.2f, 17.5f, 11.5f, 17.5f); c(10.4f, 17.5f, 9.3f, 17.3f, 8.4f, 17f)
                    c(7.2f, 18.3f, 5.6f, 19f, 4.5f, 19f); c(5.4f, 18f, 5.9f, 16.9f, 6f, 15.8f); c(5f, 14.6f, 4.5f, 13.1f, 4.5f, 11.5f); close()
                }
                drawSpark(p(19.6f, 4.6f), 2.5f * u, color)
            }
            LineIcon.Palette -> {
                // A slender quill writing a star.
                path { m(18.5f, 4.5f); c(14f, 6f, 9.5f, 10.5f, 7f, 16.5f); c(10.5f, 14.5f, 15f, 10.5f, 18.5f, 4.5f); close() }
                line(9.8f, 13.6f, 5f, 19.5f, .9f * u)
                drawSpark(p(16.8f, 17.8f), 2.4f * u, color)
            }
            LineIcon.Brush -> {
                path { m(17.5f, 4.5f); c(15f, 7.5f, 12f, 10.5f, 10f, 12.5f); l(11.5f, 14f); c(13.5f, 12f, 16.5f, 9f, 19.5f, 6.5f); close() }
                path { m(10f, 12.5f); c(7.5f, 12.8f, 6.8f, 15f, 6.5f, 17f); c(6.2f, 18.3f, 5.5f, 19f, 4.5f, 19.5f); c(7.5f, 19.8f, 11f, 18.5f, 11.5f, 14f) }
            }
            LineIcon.Trash -> {
                line(5f, 7f, 19f, 7f)
                path { m(9.5f, 7f); l(10.2f, 4.8f); l(13.8f, 4.8f); l(14.5f, 7f) }
                path { m(6.8f, 7f); l(7.8f, 19.2f); l(16.2f, 19.2f); l(17.2f, 7f) }
                line(10.3f, 10.5f, 10.6f, 16f, .9f * u); line(13.7f, 10.5f, 13.4f, 16f, .9f * u)
            }
            LineIcon.Gear -> {
                // Settings as three fine sliders, each with a diamond stop.
                listOf(7f to 9f, 12f to 15.5f, 17f to 7.5f).forEach { (y, x) ->
                    line(4.5f, y, 19.5f, y, .9f * u)
                    val d = 2f
                    drawPath(Path().apply { m(x, y - d); l(x + d, y); l(x, y + d); l(x - d, y); close() }, color)
                }
            }
        }
    }
}

/** 48 dp icon button. */
@Composable
fun IconAction(icon: LineIcon, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 20.dp, color: Color = Ink, enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier.size(48.dp)
            .pressScale(interaction, .85f)
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { LineIconView(icon, if (enabled) color else color.copy(alpha = .35f), Modifier.size(size)) }
}
