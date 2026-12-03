package app.pokepoke.ui.touch

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pokepoke.connect.BridgeState
import app.pokepoke.core.ChatEntry
import app.pokepoke.ui.GlassChipButton
import androidx.compose.ui.platform.LocalContext
import app.pokepoke.core.bubbleTexts
import app.pokepoke.ui.GlassEdge
import app.pokepoke.ui.Ink
import app.pokepoke.ui.LineIcon
import app.pokepoke.ui.LineIconView
import app.pokepoke.ui.Pink
import app.pokepoke.ui.Plum
import app.pokepoke.ui.Rose
import app.pokepoke.ui.drawSpark
import app.pokepoke.ui.glassFrame
import app.pokepoke.ui.leaning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private enum class RowKind(val fromCharacter: Boolean, val isBubble: Boolean) {
    NOTICE(false, false), BUBBLE(true, true), MINE(false, true), ERROR(false, false),
}

private data class ExchangeRow(val text: String, val kind: RowKind, val key: String, val entryId: String)

/** Gap between two bubbles of one reply, so they pop one after another. */
private const val BUBBLE_INTERVAL_MS = 650L

/** Each row pops once per app session, even when the conversation is closed and reopened. */
private val poppedRows = mutableSetOf<String>()

/**
 * The saved conversation over the blurred image: centered action notices, frosted bubbles (the character on the
 * left, typed lines on the right). It opens at the bottom; history from earlier runs ([restoredIds]) and rows already
 * shown in this run sit in place, and only new rows pop in, one at a time. The view follows the bottom unless scrolled up.
 */
@Composable
fun TouchConversation(
    entries: List<ChatEntry>,
    replying: Boolean,
    restoredIds: Set<String>,
    onSendText: (String) -> Unit,
    onContinueTouch: () -> Unit,
    modifier: Modifier = Modifier,
    bridgeState: BridgeState? = null,
    expiredIds: List<String> = emptyList(),
    onResend: (String) -> Unit = {},
    unansweredText: () -> String = { "" },
) {
    val rows = remember(entries.toList()) {
        buildList {
            entries.forEach { entry ->
                when (entry.kind) {
                    ChatEntry.Kind.NOTICE -> add(ExchangeRow(entry.text, RowKind.NOTICE, entry.id, entry.id))
                    ChatEntry.Kind.ERROR -> add(ExchangeRow(entry.text, RowKind.ERROR, entry.id, entry.id))
                    ChatEntry.Kind.USER -> bubbleTexts(entry.text).forEachIndexed { i, t -> add(ExchangeRow(t, RowKind.MINE, "${entry.id}#$i", entry.id)) }
                    ChatEntry.Kind.CHARACTER -> bubbleTexts(entry.text, assistantReply = true).forEachIndexed { i, t -> add(ExchangeRow(t, RowKind.BUBBLE, "${entry.id}#$i", entry.id)) }
                }
            }
        }
    }
    // Everything on screen from an earlier run counts as already shown.
    remember(restoredIds) { rows.filter { it.entryId in restoredIds }.mapTo(poppedRows) { it.key } }
    val existing = remember { rows.takeWhile { it.key in poppedRows }.size }
    var visibleCount by remember { mutableIntStateOf(existing) }
    val scroll = rememberScrollState(initial = if (existing > 0) Int.MAX_VALUE else 0)
    val latestRows by rememberUpdatedState(rows)
    LaunchedEffect(Unit) {
        snapshotFlow { latestRows.size }.collect { target ->
            if (visibleCount > target) visibleCount = target
            while (visibleCount < latestRows.size) {
                val revealed = latestRows[visibleCount]
                if (revealed.key !in poppedRows && visibleCount > 0 && latestRows[visibleCount - 1].kind.fromCharacter && revealed.kind.fromCharacter) {
                    delay(BUBBLE_INTERVAL_MS)
                }
                visibleCount = (visibleCount + 1).coerceAtMost(latestRows.size)
            }
        }
    }
    // Follow the bottom while content grows (new rows, streaming text) unless the reader scrolled up.
    val followSlackPx = with(LocalDensity.current) { 64.dp.toPx() }
    var following by remember { mutableStateOf(true) }
    var autoScrolling by remember { mutableStateOf(false) }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.value }.collect { value -> if (!autoScrolling) following = scroll.maxValue - value <= followSlackPx }
    }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.maxValue }.collect { max ->
            if (following && scroll.value < max) {
                autoScrolling = true
                try {
                    scroll.animateScrollTo(max)
                } catch (interrupted: CancellationException) {
                    currentCoroutineContext().ensureActive()
                } finally {
                    autoScrolling = false
                }
            }
        }
    }
    Column(modifier.background(Color.Black.copy(alpha = .3f)), horizontalAlignment = Alignment.CenterHorizontally) {
        if (bridgeState != null) {
            BridgeStrip(
                state = bridgeState,
                unansweredText = unansweredText,
                modifier = Modifier.statusBarsPadding().displayCutoutPadding().padding(top = 58.dp, start = 12.dp, end = 12.dp)
                    .widthIn(max = 620.dp).fillMaxWidth(),
            )
        }
        Column(
            Modifier.weight(1f).widthIn(max = 620.dp).fillMaxWidth().verticalScroll(scroll)
                .then(if (bridgeState == null) Modifier.statusBarsPadding().displayCutoutPadding() else Modifier)
                .padding(start = 12.dp, end = 12.dp, top = if (bridgeState == null) 72.dp else 10.dp, bottom = 16.dp),
        ) {
            if (rows.isEmpty()) {
                Text("还没有聊天记录。碰一碰 TA，或者说点什么", Modifier.fillMaxWidth().padding(top = 24.dp), style = leaning(13.sp, Ink.copy(alpha = .7f)), textAlign = TextAlign.Center)
            }
            val shown = rows.take(visibleCount)
            shown.forEachIndexed { index, row ->
                val previous = shown.getOrNull(index - 1)
                val next = rows.getOrNull(index + 1)
                val gap = when {
                    previous == null -> 0.dp
                    row.kind.isBubble && previous.kind == row.kind -> 2.dp
                    else -> 12.dp
                }
                key(row.key) {
                    val pop = remember { Animatable(if (poppedRows.add(row.key)) 0f else 1f) }
                    LaunchedEffect(Unit) { pop.animateTo(1f, spring(dampingRatio = .55f, stiffness = Spring.StiffnessMediumLow)) }
                    val mine = row.kind == RowKind.MINE
                    val popModifier = Modifier.graphicsLayer {
                        val scale = .4f + .6f * pop.value
                        scaleX = scale
                        scaleY = scale
                        alpha = pop.value.coerceIn(0f, 1f)
                        transformOrigin = TransformOrigin(if (mine) 1f else if (row.kind.isBubble) 0f else .5f, 1f)
                    }
                    when (row.kind) {
                        RowKind.NOTICE, RowKind.ERROR -> Text(
                            row.text,
                            Modifier.fillMaxWidth().padding(top = gap, start = 24.dp, end = 24.dp).then(popModifier),
                            style = leaning(12.sp, if (row.kind == RowKind.ERROR) Color(0xFFFFB4AB) else Ink.copy(alpha = .82f)),
                            textAlign = TextAlign.Center,
                        )
                        RowKind.BUBBLE, RowKind.MINE -> {
                            val tail = next == null || next.kind != row.kind
                            Box(
                                Modifier.fillMaxWidth().padding(top = gap, bottom = if (tail) 6.dp else 0.dp),
                                contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart,
                            ) {
                                val shape = BubbleShape(tail, mine)
                                Text(
                                    row.text,
                                    Modifier.fillMaxWidth(.75f).wrapContentWidth(if (mine) Alignment.End else Alignment.Start)
                                        .then(popModifier)
                                        .background(if (mine) FrostFillMine else FrostFill, shape)
                                        .border(1.dp, FrostBorder, shape)
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                )
                            }
                        }
                    }
                    // Under the last row of a send that expired before the AI picked it up.
                    if (row.entryId in expiredIds && next?.entryId != row.entryId) {
                        ExpiredLine(mine = mine || row.kind == RowKind.NOTICE, onResend = { onResend(row.entryId) })
                    }
                }
            }
            if (replying && rows.lastOrNull()?.kind != RowKind.BUBBLE) TypingStars(Modifier.padding(top = 10.dp, start = 6.dp))
        }
        TouchInputBar(
            onSend = onSendText,
            onContinueTouch = onContinueTouch,
            modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth()
                .navigationBarsPadding().displayCutoutPadding().imePadding()
                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp),
        )
    }
}

/** Three small stars breathing in turn while the character is typing. */
@Composable
private fun TypingStars(modifier: Modifier = Modifier) {
    val phase = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            phase.snapTo(0f)
            phase.animateTo(3f, tween(1200))
        }
    }
    Canvas(modifier.size(42.dp, 12.dp)) {
        for (i in 0 until 3) {
            val local = ((phase.value - i).mod(3f)).coerceIn(0f, 1f)
            val lift = kotlin.math.sin(local * Math.PI).toFloat()
            drawSpark(androidx.compose.ui.geometry.Offset(size.height / 2 + i * size.height * 1.2f, size.height / 2), size.height * (.3f + .2f * lift), Rose.copy(alpha = .45f + .55f * lift))
        }
    }
}

/**
 * Bottom row while reading, matching the bubbles above: a round frosted heart button (back to touching) and a
 * frosted pill holding the field and a small round send button that turns rose when there's something to send.
 */
@Composable
private fun TouchInputBar(onSend: (String) -> Unit, onContinueTouch: () -> Unit, modifier: Modifier = Modifier) {
    var text by rememberSaveable { mutableStateOf("") }
    val sendActive = text.isNotBlank()
    val sendPress = remember { MutableInteractionSource() }
    val burst = remember { StarBurst() }
    val scope = rememberCoroutineScope()
    val sendFill by animateColorAsState(if (sendActive) Rose else Color.White.copy(alpha = .06f), tween(200), label = "send-fill")
    val pill = androidx.compose.foundation.shape.RoundedCornerShape(22.dp)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        ContinueTouchButton(onContinueTouch)
        Row(
            Modifier.weight(1f)
                .background(FrostFill, pill)
                .border(1.dp, FrostBorder, pill)
                .padding(start = 14.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.weight(1f).heightIn(min = 34.dp, max = 112.dp),
                textStyle = TextStyle(color = Color.White, fontSize = 14.sp, lineHeight = 20.sp),
                cursorBrush = SolidColor(Rose),
                decorationBox = { inner ->
                    Box(Modifier.padding(horizontal = 2.dp, vertical = 7.dp), contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) Text("说点什么…", style = TextStyle(color = Color.White.copy(alpha = .48f), fontSize = 14.sp))
                        inner()
                    }
                },
            )
            Box(contentAlignment = Alignment.Center) {
                StarBurstOverlay(burst, Pink)
                Box(
                    Modifier.size(34.dp).pressScale(sendPress, .85f)
                        .background(sendFill, CircleShape)
                        .border(if (sendActive) 0.dp else .8.dp, if (sendActive) Color.Transparent else FrostBorder.copy(alpha = .5f), CircleShape)
                        .clickable(sendPress, null, enabled = sendActive) {
                            scope.launch { burst.burst() }
                            onSend(text)
                            text = ""
                        }
                        .semantics { contentDescription = "发送" },
                    contentAlignment = Alignment.Center,
                ) { LineIconView(LineIcon.ArrowUp, if (sendActive) Plum else Color.White.copy(alpha = .55f), Modifier.size(17.dp)) }
            }
        }
    }
}

/** Round glass button with a drawn heart and sparkles: back to touching. */
@Composable
private fun ContinueTouchButton(onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    Box(
        Modifier.size(44.dp).pressScale(press, .85f)
            .background(FrostFill, CircleShape)
            .border(1.dp, FrostBorder, CircleShape)
            .clickable(press, null, onClick = onClick)
            .semantics { contentDescription = "继续触碰" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(24.dp)) {
            val unit = size.minDimension / 24f
            fun x(v: Float) = (v * .8f + .9f) * unit
            fun y(v: Float) = (v * .8f + 3.6f) * unit
            val heart = Path().apply {
                moveTo(x(12f), y(21f))
                cubicTo(x(12f), y(21f), x(2.5f), y(15.3f), x(2.5f), y(8.8f))
                cubicTo(x(2.5f), y(5.9f), x(4.8f), y(3.6f), x(7.6f), y(3.6f))
                cubicTo(x(9.4f), y(3.6f), x(11f), y(4.6f), x(12f), y(6.1f))
                cubicTo(x(13f), y(4.6f), x(14.6f), y(3.6f), x(16.4f), y(3.6f))
                cubicTo(x(19.2f), y(3.6f), x(21.5f), y(5.9f), x(21.5f), y(8.8f))
                cubicTo(x(21.5f), y(15.3f), x(12f), y(21f), x(12f), y(21f))
                close()
            }
            drawPath(heart, Color.White, style = Stroke(1.7f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawSpark(androidx.compose.ui.geometry.Offset(20.2f * unit, 3.6f * unit), 3.6f * unit, Color.White)
            drawSpark(androidx.compose.ui.geometry.Offset(23f * unit, 9f * unit), 1.7f * unit, Color.White)
        }
    }
}

private val FrostFill = Color.Black.copy(alpha = .30f)
private val FrostFillMine = Color.White.copy(alpha = .22f)
private val FrostBorder = Color.White.copy(alpha = .38f)

/** The tapered tip drops below the rounded foot, within the bubble's side. */
private class BubbleShape(private val tail: Boolean, private val mirrored: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width
        val h = size.height
        val r = with(density) { 18.dp.toPx() }.coerceAtMost(minOf(w, h) / 2)
        if (!tail) return Outline.Rounded(RoundRect(0f, 0f, w, h, CornerRadius(r)))
        val depth = with(density) { 4.8.dp.toPx() }.coerceAtMost(r * .43f)
        val foot = minOf(r * 1.17f, w - r)
        val handle = r * .5523f
        fun x(value: Float) = if (mirrored) w - value else value
        return Outline.Generic(Path().apply {
            moveTo(x(r), 0f)
            cubicTo(x(r - handle), 0f, x(0f), r - handle, x(0f), r)
            lineTo(x(0f), h - r)
            cubicTo(x(0f), h - r + handle, x(r * .21f), h - r * .22f, x(r * .43f), h - r * .09f)
            cubicTo(x(r * .49f), h + depth * .17f, x(r * .51f), h + depth * .57f, x(r * .55f), h + depth * .91f)
            quadraticTo(x(r * .57f), h + depth * 1.05f, x(r * .63f), h + depth * .92f)
            cubicTo(x(r * .74f), h + depth * .51f, x(r * .96f), h, x(foot), h)
            lineTo(x(w - r), h)
            cubicTo(x(w - r + handle), h, x(w), h - r + handle, x(w), h - r)
            lineTo(x(w), r)
            cubicTo(x(w), r - handle, x(w - r + handle), 0f, x(w - r), 0f)
            close()
        })
    }
}


/** "已超时未送达 · 重新发送" in small grey type, under a send the AI never received in time. */
@Composable
private fun ExpiredLine(mine: Boolean, onResend: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.Center) {
        Row(
            Modifier.heightIn(min = 36.dp).pressScale(interaction, .95f)
                .clickable(interaction, null, onClickLabel = "重新发送", onClick = onResend)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("已超时未送达 · ", style = leaning(11.sp, Ink.copy(alpha = .45f)))
            Text("重新发送", style = leaning(11.sp, Rose.copy(alpha = .85f), 1.sp))
        }
    }
}

/** The opening line handed to the AI client when waking it. */
private const val KICKOFF = "来 pokepoke 陪我：调用 poke_converse 等我，收到后回应，再继续调用它（每次带上 ack_seq）。"

/**
 * MCP status under the header: the dot and what it means. When the AI isn't listening, a copy button (what was sent
 * since its last reply) and wake buttons that copy the opening line and open the AI app with it prefilled where the
 * app accepts that; pasting always works.
 */
@Composable
private fun BridgeStrip(state: BridgeState, unansweredText: () -> String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toast) { if (toast != null) { delay(2400); toast = null } }
    fun copy(text: String, label: String) {
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("pokepoke", text))
        toast = label
    }
    fun wake(url: String) {
        copy(KICKOFF, "开场白已复制，打开后可以直接粘贴发送")
        val uri = android.net.Uri.parse(url + java.net.URLEncoder.encode(KICKOFF, "UTF-8").replace("+", "%20"))
        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)) }
            .onFailure { toast = "打不开，开场白已复制" }
    }
    Column(
        modifier.glassFrame().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BridgeDot(state)
            Text(
                when (state) {
                    BridgeState.LISTENING -> "TA 正在等你，发出去马上就到"
                    BridgeState.RECONNECTING -> "TA 马上回来，现在发的会先存着"
                    BridgeState.IDLE -> "TA 暂时不在，发的会先存着"
                    BridgeState.OFFLINE -> "连不上桥接，看看电脑上的桥接还开着吗"
                },
                Modifier.padding(start = 8.dp).weight(1f),
                style = leaning(12.sp, Ink.copy(alpha = .84f)),
                lineHeight = 17.sp,
            )
        }
        if (state == BridgeState.IDLE) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassChipButton(
                    label = "复制动作",
                    onClick = {
                        val text = unansweredText()
                        if (text.isBlank()) toast = "还没有要复制的动作" else copy(text, "已复制，可以粘贴到 AI 客户端")
                    },
                    modifier = Modifier.weight(1f),
                    accent = Ink.copy(alpha = .55f),
                    textColor = Ink.copy(alpha = .85f),
                )
                GlassChipButton(
                    label = "唤醒 Claude",
                    onClick = { wake("https://claude.ai/new?q=") },
                    modifier = Modifier.weight(1f),
                    accent = Pink,
                    textColor = Pink,
                )
                GlassChipButton(
                    label = "唤醒 GPT",
                    onClick = { wake("https://chatgpt.com/?q=") },
                    modifier = Modifier.weight(1f),
                    accent = Pink,
                    textColor = Pink,
                )
            }
        }
        toast?.let { Text(it, style = leaning(11.sp, Rose.copy(alpha = .92f))) }
    }
}
