package app.pokepoke.ui.touch

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pokepoke.R
import app.pokepoke.core.TouchAction
import app.pokepoke.core.TouchGesture
import app.pokepoke.core.TouchTool
import app.pokepoke.data.TouchImage
import app.pokepoke.ui.GlassEdge
import app.pokepoke.ui.IconAction
import app.pokepoke.ui.Ink
import app.pokepoke.ui.LineIcon
import app.pokepoke.ui.LineIconView
import app.pokepoke.ui.Pink
import app.pokepoke.ui.Rose
import app.pokepoke.ui.leaning
import app.pokepoke.ui.GlassPill
import app.pokepoke.ui.glassFrame
import androidx.compose.foundation.layout.widthIn
import app.pokepoke.ui.drawSpark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun TouchTool.iconRes(): Int = when (this) {
    TouchTool.HAND -> R.drawable.ic_touch_hand
    TouchTool.FEATHER -> R.drawable.ic_touch_feather
    TouchTool.SOFT_WHIP -> R.drawable.ic_touch_whip
    TouchTool.PINCH -> R.drawable.ic_touch_pinch
    TouchTool.LICK -> R.drawable.ic_touch_lick
}

/* ---------------------------------------------------------------- heat map */

/** Transparent → pink → red → warm yellow, by heat 0..1. */
private fun heatColor(value: Float): Color {
    val v = value.coerceIn(0f, 1f)
    if (v < .04f) return Color.Transparent
    val stops = listOf(0f to Color(0x00F7A8C8), .35f to Color(0x99F48FB1), .7f to Color(0xCCE5395F), 1f to Color(0xE6FFC857))
    val upper = stops.indexOfFirst { it.first >= v }.coerceAtLeast(1)
    val (p0, c0) = stops[upper - 1]
    val (p1, c1) = stops[upper]
    val t = ((v - p0) / (p1 - p0)).coerceIn(0f, 1f)
    return Color(
        red = c0.red + (c1.red - c0.red) * t,
        green = c0.green + (c1.green - c0.green) * t,
        blue = c0.blue + (c1.blue - c0.blue) * t,
        alpha = c0.alpha + (c1.alpha - c0.alpha) * t,
    )
}

fun DrawScope.drawHeat(grid: FloatArray, columns: Int, rows: Int, bounds: Rect) {
    val cell = Size(bounds.width / columns, bounds.height / rows)
    for (j in 0 until rows) for (i in 0 until columns) {
        val color = heatColor(grid[j * columns + i])
        if (color.alpha > 0f) drawRect(color, Offset(bounds.left + i * cell.width, bounds.top + j * cell.height), Size(cell.width + .5f, cell.height + .5f))
    }
}

/* ---------------------------------------------------------------- tool rail */

/** Four tools down the right edge, scaled with the screen; the chosen one pops, gains a spinning star and a halo. */
@Composable
fun ToolRail(selected: TouchTool, railModifier: Modifier = Modifier, onSelect: (TouchTool) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().displayCutoutPadding()) {
        val scale = minOf(maxWidth, maxHeight).value / 385f
        val artSize = 48.dp * scale
        val targetSize = maxOf(48.dp, artSize)
        val gap = artSize / 4
        val railHeight = targetSize * TouchTool.entries.size + gap * (TouchTool.entries.size - 1)
        val lift = minOf(maxHeight * .1f, ((maxHeight - railHeight) / 2).coerceAtLeast(0.dp))
        Column(
            Modifier.align(Alignment.CenterEnd).offset(y = -lift).padding(end = 19.dp * scale).then(railModifier).selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            TouchTool.entries.forEach { tool ->
                val isSelected = selected == tool
                val tint by animateColorAsState(if (isSelected) Pink else Color(0xFFE0DDE3), tween(220), label = "tool-tint")
                val pop = remember { Animatable(1f) }
                val spin = remember { Animatable(if (isSelected) 1f else 0f) }
                val halo = remember { Animatable(0f) }
                LaunchedEffect(isSelected) {
                    if (isSelected) {
                        launch { pop.snapTo(.82f); pop.animateTo(1f, spring(dampingRatio = .38f, stiffness = Spring.StiffnessMediumLow)) }
                        launch { halo.snapTo(1f); halo.animateTo(0f, tween(520)) }
                        spin.snapTo(0f)
                        spin.animateTo(1f, spring(dampingRatio = .6f, stiffness = Spring.StiffnessLow))
                    } else {
                        spin.snapTo(0f)
                    }
                }
                val interaction = remember { MutableInteractionSource() }
                Box(
                    Modifier.size(targetSize)
                        .pressScale(interaction, .88f)
                        .selectable(isSelected, interactionSource = interaction, indication = null, role = Role.RadioButton, onClick = { onSelect(tool) })
                        .semantics { contentDescription = tool.label },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(artSize)) {
                        val h = halo.value
                        if (h > 0f) {
                            val r = size.minDimension / 2 * (1.05f + (1f - h) * .35f)
                            drawCircle(Brush.radialGradient(listOf(Pink.copy(alpha = .45f * h), Color.Transparent), radius = r), radius = r)
                        }
                    }
                    Icon(painterResource(tool.iconRes()), null, Modifier.size(artSize).graphicsLayer { scaleX = pop.value; scaleY = pop.value }, tint)
                    if (isSelected) {
                        Icon(
                            painterResource(R.drawable.ic_touch_spark), null,
                            Modifier.size(artSize).graphicsLayer {
                                rotationZ = (1f - spin.value) * -90f
                                alpha = spin.value.coerceIn(0f, 1f)
                                scaleX = .6f + .4f * spin.value
                                scaleY = .6f + .4f * spin.value
                            },
                            tint,
                        )
                    }
                }
            }
        }
    }
}

/* ---------------------------------------------------------------- pending list */

/** One queued action: the tool's icon (a heart for a kiss), its words, and × to drop just this one. */
@Composable
fun PendingActionRow(text: String, action: TouchAction, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).background(Color.White.copy(alpha = .05f)).padding(start = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp).border(.6.dp, Pink.copy(alpha = .35f)), contentAlignment = Alignment.Center) {
            if (action.gesture == TouchGesture.KISS) LineIconView(LineIcon.Heart, Pink, Modifier.size(15.dp))
            else Icon(painterResource(action.tool.iconRes()), null, Modifier.size(28.dp), Pink)
        }
        Text(text, Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp), color = Ink, fontSize = 14.sp, lineHeight = 19.sp)
        IconAction(LineIcon.Close, "删掉这个动作", onRemove, size = 12.dp, color = Ink.copy(alpha = .5f))
    }
}

/* ---------------------------------------------------------------- editor */

/** Saved images (× on the selected one deletes it) and a + tile to add another. */
@Composable
fun ImageStrip(
    images: List<TouchImage>,
    selectedId: String?,
    enabled: Boolean,
    onSelect: (TouchImage) -> Unit,
    onDelete: (TouchImage) -> Unit,
    onAdd: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        images.forEach { entry ->
            val selected = entry.id == selectedId
            val thumb by produceState<Bitmap?>(null, entry.path) { value = withContext(Dispatchers.IO) { decodeSampled(entry.path, 120) } }
            val press = remember { MutableInteractionSource() }
            Box(Modifier.size(60.dp)) {
                Box(
                    Modifier.size(54.dp).align(Alignment.BottomStart)
                        .clip(RectangleShape)
                        .background(Color(0xFF3B293D))
                        .border(if (selected) 1.2.dp else .6.dp, if (selected) Pink else GlassEdge)
                        .pressScale(press, .9f)
                        .clickable(press, null, enabled = enabled) { onSelect(entry) }
                        .semantics { contentDescription = "触碰图" },
                ) {
                    thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
                if (selected) {
                    Box(
                        Modifier.align(Alignment.TopEnd).size(22.dp)
                            .background(Color(0xE0201822))
                            .border(.6.dp, GlassEdge)
                            .clickable(enabled = enabled) { onDelete(entry) }
                            .semantics { contentDescription = "删除这张图" },
                        contentAlignment = Alignment.Center,
                    ) { LineIconView(LineIcon.Close, Ink, Modifier.size(11.dp)) }
                }
            }
        }
        Box(
            Modifier.padding(top = 6.dp).size(54.dp)
                .border(.6.dp, GlassEdge)
                .clickable(enabled = enabled, onClick = onAdd)
                .semantics { contentDescription = "添加触碰图" },
            contentAlignment = Alignment.Center,
        ) { LineIconView(LineIcon.Plus, Ink.copy(alpha = .7f), Modifier.size(20.dp)) }
    }
}

/** Two-segment toggle with a sliding hairline frame and a small star on the active side. */
@Composable
fun SegmentTabs(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(36.dp).border(.6.dp, GlassEdge.copy(alpha = .5f)).padding(3.dp)) {
        val segment = maxWidth / options.size
        val offset by animateDpAsState(segment * selected, spring(dampingRatio = .7f, stiffness = Spring.StiffnessMediumLow), label = "tab")
        Box(Modifier.offset(x = offset).width(segment).fillMaxHeight().background(Pink.copy(alpha = .16f)).border(.6.dp, Rose.copy(alpha = .8f)))
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { index, option ->
                val interaction = remember { MutableInteractionSource() }
                val color by animateColorAsState(if (index == selected) Ink else Ink.copy(alpha = .55f), tween(200), label = "tab-text")
                Box(
                    Modifier.weight(1f).fillMaxHeight().pressScale(interaction, .95f).clickable(interaction, null) { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) { Text(option, style = leaning(13.sp, color, 2.sp)) }
            }
        }
    }
}

/** A named region: its colour mark (matching the paint on the image), name, redraw and delete. Tap to highlight it. */
@Composable
fun RegionRow(name: String, color: Color, highlighted: Boolean, enabled: Boolean, onClick: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val fill by animateColorAsState(if (highlighted) color.copy(alpha = .16f) else Color.White.copy(alpha = .04f), tween(220), label = "region-row")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).pressScale(interaction, .98f)
            .background(fill)
            .border(.6.dp, if (highlighted) color.copy(alpha = .7f) else Color.Transparent)
            .clickable(interaction, null, enabled = enabled, onClick = onClick)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(10.dp)) { drawSpark(center, size.minDimension / 2, color) }
        Text(name, Modifier.weight(1f).padding(horizontal = 10.dp), color = Ink, fontSize = 14.sp, fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal)
        IconAction(LineIcon.Brush, "重画$name", onEdit, size = 16.dp, color = Ink.copy(alpha = .7f), enabled = enabled)
        IconAction(LineIcon.Trash, "删除$name", onDelete, size = 16.dp, color = Ink.copy(alpha = .7f), enabled = enabled)
    }
}

/** Hairline-underlined field for the region's name. */
@Composable
fun RegionNameField(value: String, onChange: (String) -> Unit) {
    Column {
        Text("位置名称", style = leaning(11.sp, Ink.copy(alpha = .55f), 1.sp))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = Ink, fontSize = 16.sp),
            cursorBrush = SolidColor(Rose),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            decorationBox = { inner ->
                Column {
                    Box(Modifier.padding(vertical = 8.dp)) {
                        if (value.isEmpty()) Text("比如左脸颊", style = leaning(16.sp, Ink.copy(alpha = .35f)))
                        inner()
                    }
                    Box(Modifier.fillMaxWidth().height(.6.dp).background(Brush.horizontalGradient(listOf(Rose, Rose.copy(alpha = .15f)))))
                }
            },
        )
    }
}

/** Palette for painted regions, one colour per region in order. */
private val RegionPalette = listOf(
    Color(0xFFF7A8C8), Color(0xFF9EC9FF), Color(0xFFFFD58A), Color(0xFFA8E6C2), Color(0xFFD1B3FF), Color(0xFFFFB199),
)

fun regionColor(index: Int): Color = RegionPalette[index.mod(RegionPalette.size)]


/* ---------------------------------------------------------------- collapsed panel */

/**
 * The bottom panel shrunk to a slim glass bar: tap it to open the panel again. With [onSend] (the touch queue)
 * the bar carries its own send button, so queued actions can go out without expanding.
 */
@Composable
fun CollapsedPanelBar(
    title: String,
    detail: String?,
    onExpand: () -> Unit,
    onSend: (() -> Unit)? = null,
    sendBurst: StarBurst? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier.widthIn(max = 620.dp).fillMaxWidth().heightIn(min = 52.dp)
            .glassFrame()
            .pressScale(interaction, .98f)
            .clickable(interaction, null, role = Role.Button, onClickLabel = "展开面板", onClick = onExpand)
            .padding(start = 30.dp, end = if (onSend != null) 8.dp else 22.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = leaning(14.sp, Ink, 1.sp))
        LineIconView(LineIcon.ChevronUp, Rose, Modifier.padding(start = 6.dp).size(13.dp))
        Text(
            detail.orEmpty(),
            Modifier.weight(1f).padding(start = 12.dp),
            style = leaning(12.sp, Ink.copy(alpha = .55f)),
            maxLines = 1,
        )
        if (onSend != null) {
            Box(contentAlignment = Alignment.Center) {
                if (sendBurst != null) StarBurstOverlay(sendBurst, Rose)
                GlassPill("发送", onClick = onSend)
            }
        }
    }
}

/* ---------------------------------------------------------------- MCP status */

/** Green: the AI is waiting for you. Yellow: it's about to call again. Grey: it isn't listening. Dim: no bridge. */
fun bridgeColor(state: app.pokepoke.connect.BridgeState): Color = when (state) {
    app.pokepoke.connect.BridgeState.LISTENING -> Color(0xFF9EE6B4)
    app.pokepoke.connect.BridgeState.RECONNECTING -> Color(0xFFFFD58A)
    app.pokepoke.connect.BridgeState.IDLE -> Color(0xFFB9AFB8)
    app.pokepoke.connect.BridgeState.OFFLINE -> Color(0xFF6E6470)
}

/** A small glowing dot; it breathes while the AI is listening. */
@Composable
fun BridgeDot(state: app.pokepoke.connect.BridgeState, modifier: Modifier = Modifier) {
    val color by animateColorAsState(bridgeColor(state), tween(300), label = "bridge-dot")
    val pulse = remember { Animatable(0f) }
    LaunchedEffect(state) {
        if (state == app.pokepoke.connect.BridgeState.LISTENING) {
            while (true) {
                pulse.snapTo(0f)
                pulse.animateTo(1f, tween(1600))
            }
        } else pulse.snapTo(0f)
    }
    Canvas(modifier.size(14.dp).semantics { contentDescription = app.pokepoke.connect.McpBridgeClient.stateLabel(state) }) {
        val r = size.minDimension / 2
        if (pulse.value > 0f) drawCircle(color.copy(alpha = .35f * (1f - pulse.value)), r * (.5f + .5f * pulse.value))
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = .45f), Color.Transparent), radius = r), r)
        drawCircle(color, r * .32f)
    }
}
