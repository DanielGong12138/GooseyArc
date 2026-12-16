// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.designsystem.goosePainter
import xyz.goosegba.arc.core.designsystem.wordmarkPainter
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.feature.library.BrandPainters
import xyz.goosegba.arc.feature.library.cartRect
import xyz.goosegba.arc.feature.library.drawCartridge
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/*
 * Cartridge insert animation (F-CART-02 / F-CART-03, ANIMATION_REFERENCE §3, UI_SPEC §7), new code.
 * Design timeline, full mode ≈ 2.42 s (quick start ≈ 1.2 s):
 *   ① 0–320 ms     library darkens; the machine rises from a small centred state
 *   ② 0–620 ms     the cartridge lifts out of its slot (the slot shows empty) and flies over the machine's slot,
 *                  turning upright on the way; about 15 % of the machine width (landscape) / 30 % (portrait)
 *   ③ 620–1020 ms  it slides down into the machine; the part inside is hidden by the body
 *   ④ 1020–1220 ms the machine gives a small shake + a synthesised click
 *   ⑤ 1220–1860 ms the power LED lights with a glow, the screen goes from black to the brand boot screen
 *   ⑥ 1860–2420 ms the machine zooms to fill the screen, matching the game screen exactly
 *   ⑦ then the game screen continues with the same boot screen until the core's first frame (no black gap)
 * The clock is the frame clock with a fixed duration scale of 1, so the system "animator duration
 * scale" (even 0) does not shorten it; "reduce motion" skips it; a tap skips to the game; back cancels.
 * The key layer is drawn on top of the boot screen throughout.
 */

const val INSERT_FULL_MS = 2420L
const val INSERT_QUICK_MS = 1200L
private const val DEBUG_INSERT = false

private object FixedScale : MotionDurationScale { override val scaleFactor: Float = 1f }

private fun seg(t: Float, a: Float, b: Float) = ((t - a) / (b - a)).coerceIn(0f, 1f)
private fun easeOut(x: Float) = 1f - (1f - x) * (1f - x) * (1f - x)
private fun easeInOut(x: Float) = if (x < 0.5f) 4 * x * x * x else 1 - (-2 * x + 2).let { it * it * it } / 2

@Composable
fun InsertAnimation(
    platform: Platform,
    cover: ImageBitmap?,
    /** The tapped cartridge's slot in root px (null = start from the screen centre). */
    from: Rect?,
    landscape: Boolean,
    quick: Boolean,
    layouts: LayoutStore,
    opacity: Float,
    soundOn: Boolean,
    onDone: () -> Unit,
    /** Batch 6: keys drawn in the current style during the animation. */
    skin: PadSkin = PadSkin(),
    onCancel: () -> Unit,
) {
    val total = (if (quick) INSERT_QUICK_MS else INSERT_FULL_MS) * (if (DEBUG_INSERT) 8 else 1)
    val k = total / INSERT_FULL_MS.toFloat()
    var t by remember { mutableFloatStateOf(0f) } // design-time ms (0–2420)
    var finished by remember { mutableStateOf(false) }
    val done by rememberUpdatedState(onDone)
    val family = LayoutFamily.of(platform)

    fun finish() {
        if (finished) return
        finished = true
        done()
    }

    LaunchedEffect(Unit) {
        val started = SystemClock.elapsedRealtime()
        var clicked = false
        withContext(FixedScale) {
            var start = -1L
            while (!finished) {
                val now = withFrameNanos { it }
                if (start < 0) start = now
                t = ((now - start) / 1_000_000f / k).coerceAtMost(INSERT_FULL_MS.toFloat())
                if (!clicked && t >= 1020f) {
                    clicked = true
                    if (soundOn) launch(Dispatchers.Default) { playClick() }
                }
                if (t >= INSERT_FULL_MS) break
            }
        }
        Log.i("GA-insert", "insert animation ${SystemClock.elapsedRealtime() - started} ms (design $total ms, quick=$quick)")
        // Navigation must happen on the main thread whatever dispatcher drove the frame clock.
        withContext(Dispatchers.Main.immediate) { finish() }
    }
    BackHandler { finished = true; onCancel() }

    val measurer = rememberTextMeasurer(16)
    val swapText = ndsSwapName(NdsScreens.SwapLabel.EXCHANGE)
    val brand = BrandPainters(goosePainter(), wordmarkPainter())
    BoxWithConstraints(
        Modifier.fillMaxSize().testTag("insertAnimation")
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { finish() },
    ) {
        val density = LocalDensity.current.density
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        // D-133: the keys (and the picture place) the game will show, so the last animation frame matches it
        val layout = rememberShownLayout(layouts, family, landscape, rememberLayoutCanvas(w, h))
        // ① / ⑥ machine scale: 0.32 → 0.45 while rising, 0.45 → 1 when zooming in.
        val rise = easeOut(seg(t, 0f, 320f))
        val zoom = easeInOut(seg(t, 1860f, 2420f))
        val scale = (0.32f + 0.13f * rise) + (1f - 0.45f) * zoom
        // ④ shake: decaying 3 dp wiggle.
        val shakeT = seg(t, 1020f, 1220f)
        val shake = if (shakeT in 0.001f..0.999f) (3f * density * sin(shakeT * 6 * PI).toFloat() * exp(-3f * shakeT)) else 0f
        val led = seg(t, 1220f, 1420f)
        val boot = seg(t, 1420f, 1760f)

        // Dimmed library.
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f * rise)))
        // Machine + keys, scaled about the centre (keys on top of the boot screen, §3.3 #5).
        Box(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = shake; alpha = rise }) {
            Machine(platform, landscape, Modifier.fillMaxSize(), ledOn = led, screen = layout.screen) {
                Box(Modifier.fillMaxSize().background(Color.Black))
                if (boot > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = boot }) { BootScreen(platform) }
            }
            Canvas(Modifier.fillMaxSize()) {
                for (s in resolveSlots(layout, family, landscape, size.width, size.height, density, opacity, hidden = if (family == LayoutFamily.NDS) setOf(PadKey.REWIND) else emptySet())) drawKey(s, null, measurer, platform, landscape, swapLabel = swapText, skin = skin)
            }
        }
        // ② / ③ the cartridge, and from ④ on the inserted cartridge as part of the machine (batch 3.1):
        // it stays partly visible above the body, moves with the shake and scales with the zoom until the
        // machine fills the screen (the exposed part then leaves the top edge naturally — no sudden vanish).
        Canvas(Modifier.fillMaxSize().testTag("insertCartridge")) {
            val start = from ?: Rect(w / 2f - 60f * density, h * 0.7f, w / 2f + 60f * density, h * 0.7f + 104f * density)
            val c0 = cartRect(platform, Size(start.width, start.height)).translate(start.topLeft)
            // Machine-local cartridge (full-size machine coordinates; the slot is in the body's top edge, centred).
            val cwL = w * (if (landscape) INSERT_CART_WIDTH_LAND else INSERT_CART_WIDTH_PORT)
            val chL = cwL * (c0.height / c0.width)
            val gapL = 6f * density / maxOf(scale, 0.01f)
            val hover = Rect(w / 2f - cwL / 2f, -gapL - chL, w / 2f + cwL / 2f, -gapL)
            val exposed = insertExposure(platform)
            val seated = Rect(hover.left, -chL * exposed, hover.right, chL * (1f - exposed))
            fun toScreen(r: Rect) = Rect(
                w / 2f + (r.left - w / 2f) * scale + shake, h / 2f + (r.top - h / 2f) * scale,
                w / 2f + (r.right - w / 2f) * scale + shake, h / 2f + (r.bottom - h / 2f) * scale,
            )
            val bodyTop = h / 2f - h / 2f * scale // the scaled machine's top edge on screen
            val fly = easeInOut(seg(t, 0f, 620f))
            val ins = easeInOut(seg(t, 620f, 1020f))
            val r = if (t < 620f) lerp(c0, toScreen(hover), fly) else toScreen(lerp(hover, seated, ins))
            val tiltDeg = if (t < 620f) -8f * sin(fly * PI).toFloat() else 0f // turns on the way, lands upright
            if (t >= 620f) {
                // Slot opening in the body's top edge (drawn on the body, behind the cartridge).
                val sw = r.width * 1.10f
                drawRoundRect(
                    Color(0xFF05070A), topLeft = androidx.compose.ui.geometry.Offset(r.center.x - sw / 2f, bodyTop - 1.2f * density * scale),
                    size = Size(sw, 3.2f * density * scale), cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.6f * density * scale),
                )
            }
            // Only the part above the body's top edge is visible once the cartridge enters the slot.
            clipRect(0f, 0f, size.width, if (t >= 620f) bodyTop else size.height) {
                rotate(tiltDeg, pivot = r.center) { drawCartridge(measurer, brand, platform, r, 1f, cover) }
                if (t >= 620f) {
                    // Contact shadow where the cartridge disappears into the body.
                    val sh = r.height * 0.16f
                    drawRect(
                        androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)), startY = bodyTop - sh, endY = bodyTop),
                        topLeft = androidx.compose.ui.geometry.Offset(r.left, bodyTop - sh), size = Size(r.width, sh),
                    )
                }
            }
        }
    }
}

/** Cartridge width relative to the full machine width (ANIMATION_REFERENCE §3.1 ②). */
const val INSERT_CART_WIDTH_LAND = 0.15f
const val INSERT_CART_WIDTH_PORT = 0.30f

/**
 * Share of the cartridge height left visible above the machine once inserted (batch 3.1, owner: ≈30 %,
 * tuned per platform's original cartridge proportions): the narrow GB / GBC / NDS cartridges are taller,
 * the wide GBA cartridge is shorter, so it shows a little more to keep its label readable.
 */
fun insertExposure(p: Platform): Float = when (p.filterGroup) {
    Platform.FC -> 0.32f
    Platform.GBA -> 0.34f
    else -> 0.30f
}

private fun lerp(a: Rect, b: Rect, t: Float) = Rect(
    a.left + (b.left - a.left) * t, a.top + (b.top - a.top) * t, a.right + (b.right - a.right) * t, a.bottom + (b.bottom - a.bottom) * t,
)

/** ≈0.6 s synthesised "click" (two transients + a soft thud), generated in code — no audio file. */
private fun playClick() {
    val rate = 22050
    val n = (rate * 0.6).toInt()
    val pcm = ShortArray(n)
    val rnd = java.util.Random(7)
    for (i in 0 until n) {
        val s = i / rate.toDouble()
        var v = 0.0
        if (s < 0.012) v += (rnd.nextDouble() * 2 - 1) * 0.55 * (1 - s / 0.012)
        val s2 = s - 0.075
        if (s2 in 0.0..0.01) v += (rnd.nextDouble() * 2 - 1) * 0.35 * (1 - s2 / 0.01)
        v += sin(2 * PI * 140 * s) * 0.28 * exp(-s * 22)
        pcm[i] = (v.coerceIn(-1.0, 1.0) * 32767 * 0.6).toInt().toShort()
    }
    runCatching {
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 2).build()
        track.write(pcm, 0, n)
        track.play()
        Thread.sleep(700)
        track.release()
    }
}
