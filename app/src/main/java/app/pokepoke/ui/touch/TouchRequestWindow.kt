package app.pokepoke.ui.touch

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pokepoke.ui.Ink
import app.pokepoke.ui.Rose
import app.pokepoke.ui.display
import app.pokepoke.ui.glassFrame
import app.pokepoke.ui.leaning

/**
 * "TA 想让你亲亲 TA 的左脸颊": the character's touch request, or its retry line after a miss. A glass card over a dim
 * scrim that swallows touches until the button is tapped. Laid out on a 286 dp design card and scaled as a whole.
 */
@Composable
fun TouchRequestWindow(message: String, button: String, onConfirm: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().semantics { dialog() }, contentAlignment = Alignment.Center) {
        val scale = minOf(maxWidth / 385.dp, maxHeight / 290.dp, 1.16f)
        Box(
            Modifier.fillMaxSize().background(Color(0x401B1320)).pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
            },
        )
        Column(
            Modifier.width(286.dp * scale).glassFrame()
                .padding(start = 25.dp * scale, end = 25.dp * scale, top = 30.dp * scale, bottom = 12.dp * scale),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp * scale),
        ) {
            Text(
                "“$message”",
                Modifier.fillMaxWidth().heightIn(min = 54.dp * scale).padding(horizontal = 6.dp * scale, vertical = 9.dp * scale),
                style = leaning(15.sp * scale, Ink),
                lineHeight = 23.sp * scale,
                textAlign = TextAlign.Center,
            )
            Box(
                Modifier.width(126.dp * scale).heightIn(min = maxOf(48.dp, 48.dp * scale))
                    .clickable(role = Role.Button, onClick = onConfirm),
                contentAlignment = Alignment.Center,
            ) {
                // A thin rule fading out to both sides, with a small diamond at each end of the label.
                Canvas(Modifier.fillMaxWidth().height(5.dp * scale)) {
                    val ink = Rose.copy(alpha = .72f)
                    for (mirror in listOf(false, true)) {
                        fun x(f: Float) = size.width * if (mirror) 1f - f else f
                        drawLine(
                            Brush.horizontalGradient(
                                if (mirror) listOf(ink, Color.Transparent) else listOf(Color.Transparent, ink),
                                minOf(x(0f), x(.23f)), maxOf(x(0f), x(.23f)),
                            ),
                            Offset(x(0f), center.y), Offset(x(.23f), center.y), .6.dp.toPx(),
                        )
                        drawPath(Path().apply {
                            moveTo(x(.25f), center.y - size.height * .32f)
                            lineTo(x(.265f), center.y)
                            lineTo(x(.25f), center.y + size.height * .32f)
                            lineTo(x(.235f), center.y)
                            close()
                        }, ink)
                    }
                }
                Text(button, style = display(13.sp * scale, Color(0xFFFFDED7), 1.2.sp * scale))
            }
        }
    }
}
