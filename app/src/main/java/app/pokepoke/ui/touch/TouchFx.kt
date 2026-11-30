package app.pokepoke.ui.touch

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import app.pokepoke.core.TouchGesture
import app.pokepoke.core.TouchTool
import app.pokepoke.ui.drawSpark
import kotlin.random.Random

/* ---------------------------------------------------------------- sounds */

/**
 * Short soft sound effects, synthesised in code (no bundled audio, nothing to license). Written once as small
 * WAV files in the cache and played through a SoundPool. Silent when the phone is on silent or vibrate.
 */
class TouchSounds(context: Context) {
    enum class Effect { SELECT, SEND, TAP, FEATHER, WHIP, PINCH, KISS }

    private val audio = context.getSystemService(AudioManager::class.java)
    private val pool = SoundPool.Builder()
        .setMaxStreams(4)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .build()
    private val ids: Map<Effect, Int> = run {
        val dir = File(context.cacheDir, "touch-sfx").apply { mkdirs() }
        Effect.entries.associateWith { effect ->
            // A recorded sample in res/raw (touch_sfx_<effect>.wav) replaces the synthesized one when present.
            @Suppress("DiscouragedApi")
            val raw = context.resources.getIdentifier("touch_sfx_${effect.name.lowercase()}", "raw", context.packageName)
            if (raw != 0) {
                pool.load(context, raw, 1)
            } else {
                val file = File(dir, "${effect.name.lowercase()}-v1.wav")
                if (!file.exists()) file.writeBytes(wav(synth(effect)))
                pool.load(file.absolutePath, 1)
            }
        }
    }

    fun play(effect: Effect, volume: Float = 1f) {
        if (audio?.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        val id = ids[effect] ?: return
        // A little pitch and level variation so repeated strokes and lashes never sound stamped.
        val rate = when (effect) {
            Effect.FEATHER -> .94f + Random.nextFloat() * .12f
            Effect.WHIP -> .93f + Random.nextFloat() * .14f
            else -> 1f
        }
        val gain = when (effect) {
            Effect.FEATHER, Effect.WHIP -> .92f + Random.nextFloat() * .14f
            else -> 1f
        }
        val v = (volume * gain * when (effect) {
            Effect.FEATHER -> .24f
            Effect.WHIP -> .88f
            Effect.TAP -> .5f
            Effect.SELECT -> .55f
            else -> .7f
        }).coerceIn(0f, 1f)
        pool.play(id, v, v, 1, 0, rate)
    }

    fun release() = pool.release()

    private fun synth(effect: Effect): FloatArray {
        val random = Random(effect.ordinal + 7)
        fun buffer(seconds: Float) = FloatArray((RATE * seconds).toInt())
        fun t(i: Int) = i.toFloat() / RATE
        return when (effect) {
            Effect.SELECT -> buffer(.16f).also { out ->
                for (i in out.indices) {
                    val time = t(i)
                    val env = exp(-time * 34f) * (1f - exp(-time * 900f))
                    out[i] = env * (.7f * sin(2 * PI * 1320 * time).toFloat() + .3f * sin(2 * PI * 2640 * time).toFloat())
                }
            }
            Effect.SEND -> buffer(.28f).also { out ->
                for (i in out.indices) {
                    val time = t(i)
                    val freq = if (time < .09f) 880f else 1318f
                    val local = if (time < .09f) time else time - .09f
                    val env = exp(-local * 18f) * (1f - exp(-local * 700f))
                    out[i] = env * (.75f * sin(2 * PI * freq * time).toFloat() + .25f * sin(2 * PI * freq * 2 * time).toFloat())
                }
            }
            Effect.TAP -> buffer(.07f).also { out ->
                for (i in out.indices) {
                    val time = t(i)
                    out[i] = exp(-time * 70f) * sin(2 * PI * (260 - 900 * time) * time).toFloat()
                }
            }
            Effect.FEATHER -> buffer(.22f).also { out ->
                var low = 0f
                for (i in out.indices) {
                    val time = t(i)
                    val env = sin(PI * time / .22f).toFloat()
                    val noise = random.nextFloat() * 2 - 1
                    low += (noise - low) * .35f
                    out[i] = env * (noise - low) * .6f
                }
            }
            Effect.WHIP -> buffer(.2f).also { out ->
                for (i in out.indices) {
                    val time = t(i)
                    val crack = exp(-time * 60f) * (random.nextFloat() * 2 - 1)
                    val thump = exp(-time * 22f) * sin(2 * PI * (140 - 200 * time) * time).toFloat()
                    out[i] = .7f * crack + .6f * thump
                }
            }
            Effect.PINCH -> buffer(.12f).also { out ->
                for (i in out.indices) {
                    val time = t(i)
                    val env = exp(-time * 30f) * (1f - exp(-time * 600f))
                    out[i] = env * sin(2 * PI * (520 - 1600 * time) * time).toFloat()
                }
            }
            Effect.KISS -> buffer(.18f).also { out ->
                for (i in out.indices) {
                    val time = t(i)
                    val env = exp(-time * 20f) * (1f - exp(-time * 400f))
                    val pop = exp(-time * 120f) * (random.nextFloat() * 2 - 1) * .4f
                    out[i] = env * sin(2 * PI * (620 + 1400 * time) * time).toFloat() * .8f + pop
                }
            }
        }
    }

    private fun wav(samples: FloatArray): ByteArray {
        val pcm = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        val peak = samples.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1e-3f)
        samples.forEach { pcm.putShort(((it / peak) * .8f * Short.MAX_VALUE).toInt().toShort()) }
        val data = pcm.array()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.size)
        }
        return ByteArrayOutputStream().apply { write(header.array()); write(data) }.toByteArray()
    }

    private companion object {
        const val RATE = 22050
    }
}

fun TouchTool.soundEffect(gesture: TouchGesture): TouchSounds.Effect = when {
    gesture == TouchGesture.KISS -> TouchSounds.Effect.KISS
    this == TouchTool.FEATHER -> TouchSounds.Effect.FEATHER
    this == TouchTool.SOFT_WHIP -> TouchSounds.Effect.WHIP
    this == TouchTool.PINCH -> TouchSounds.Effect.PINCH
    else -> TouchSounds.Effect.TAP
}

/* ---------------------------------------------------------------- press feedback */

/** Shrinks a little while pressed and springs back on release. */
@Composable
fun Modifier.pressScale(interaction: MutableInteractionSource, pressed: Float = .93f): Modifier {
    val isPressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (isPressed) pressed else 1f,
        spring(dampingRatio = .45f, stiffness = Spring.StiffnessMedium),
        label = "press-scale",
    )
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

/* ---------------------------------------------------------------- star burst */

/** A handful of tiny four-point stars that fly outward and fade; restart with [burst]. */
class StarBurst {
    val progress = Animatable(1f)
    private var seed = 0

    suspend fun burst() {
        seed++
        progress.snapTo(0f)
        progress.animateTo(1f, tween(620))
    }

    fun DrawScope.drawStars(color: Color) {
        val p = progress.value
        if (p >= 1f) return
        val random = Random(seed)
        val center = Offset(size.width / 2, size.height / 2)
        val reach = size.minDimension * 1.05f
        repeat(7) { index ->
            val angle = (index / 7f) * 2 * PI.toFloat() + random.nextFloat() * .5f
            val distance = reach * (.45f + .55f * easeOut(p)) * (.8f + random.nextFloat() * .4f)
            val point = center + Offset(cos(angle) * distance, sin(angle) * distance)
            val r = size.minDimension * (.07f + random.nextFloat() * .05f) * (1f - p * .6f)
            drawSpark(point, r, color.copy(alpha = (1f - p) * color.alpha))
        }
    }

    private fun easeOut(x: Float) = 1f - (1f - x) * (1f - x)
}

/** Overlay for a [Box]: draws the burst around the content without taking layout space. */
@Composable
fun BoxScope.StarBurstOverlay(burst: StarBurst, color: Color) {
    Canvas(Modifier.matchParentSize().graphicsLayer { clip = false }) {
        with(burst) { drawStars(color) }
    }
}
