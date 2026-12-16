// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.DisposableEffect
import android.content.Context
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.Buttons
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Virtual pad, default style "GooseyArc方向键" (renamed by the owner 2026-12-01, formerly "GooseyArc 圆盘（跟手）") + "GooseyArc 机械键" (INPUT_SPEC §4.1 #7 / §4.2 #7,
 * UI_VISUAL_REFERENCE §5.2, ANIMATION_REFERENCE §7). All drawing and input logic is new code.
 *
 * Motion (A-14 / A-15 / A-16):
 * - keys: press reaches the bottom within 1–2 frames (critically damped), release springs back with a
 *   slight overshoot (under-damped) in about 120 ms; the key cap sinks, shrinks a little, the highlight
 *   dims and the drop shadow pulls in;
 * - D-pad disc: tilts towards the finger almost at once and squashes along the tilt; the pressed
 *   direction's arrow turns platform colour; on release an under-damped spring returns it to centre
 *   with a small bounce;
 * - fast-forward dial: the knob follows the finger and snaps to 1× 2× 3× 5× 8×; the current number is
 *   platform colour; on release it settles on the nearest stop with a spring;
 * - L / R, SELECT / START, ☰ and the flat rewind key use the same press / rebound.
 */

val FF_STOPS = intArrayOf(1, 2, 3, 5, 8)

/** Key press / release springs, fitted to the owner's 100 fps recording (batch 4 follow-up). */
const val KEY_PRESS_STIFFNESS = 3600f
const val KEY_RELEASE_DAMPING = 0.6f
const val KEY_RELEASE_STIFFNESS = 2000f
/** D-pad disc shift towards the pressed direction, as a fraction of its radius (recording: ~12 %). */
const val DPAD_SHIFT = 0.12f

/**
 * Pressed look of every mechanical key (A/B/X/Y, L/R, SELECT/START, ☰ and added keys): the face goes
 * down into the dark — measured 88 → 56 (A, desaturated), 73 → 37 (B), 80 → 41 (L) — i.e. about half
 * the brightness and most of the colour gone. [p] is the press depth (negative while overshooting on
 * release, which lightens the face slightly).
 */
fun pressedFace(c: Color, p: Float): Color {
    val d = p.coerceIn(-0.25f, 1f)
    val lum = 0.299f * c.red + 0.587f * c.green + 0.114f * c.blue
    val sat = if (d > 0f) 1f - 0.75f * d else 1f
    val k = if (d > 0f) 1f - 0.48f * d else 1f - 0.5f * d // overshoot: up to ~+12 %
    fun ch(v: Float) = ((lum + (v - lum) * sat) * k).coerceIn(0f, 1f)
    return Color(ch(c.red), ch(c.green), ch(c.blue), c.alpha)
}

/** One drawn key in px. */
data class KeySlot(val id: String, val key: PadKey?, val custom: CustomKey?, val center: Offset, val size: Size, val alpha: Float, val vertical: Boolean = false) {
    val rect: Rect get() = Rect(center.x - size.width / 2, center.y - size.height / 2, center.x + size.width / 2, center.y + size.height / 2)
    val ref: KeySlotRef get() = KeySlotRef(id, key, custom)
    val round: Boolean get() = key == PadKey.A || key == PadKey.B || key == PadKey.X || key == PadKey.Y || key == PadKey.MENU || key == PadKey.REWIND || key == PadKey.DPAD || custom != null
}

/** Resolves a layout to px slots on a [w] x [h] canvas. Face-button spacing scales around the A/B(/X/Y) centre. */
fun resolveSlots(
    layout: PadLayout, family: LayoutFamily, landscape: Boolean, w: Float, h: Float, dp: Float, opacity: Float,
    /** Keys not shown (NDS: the rewind key while rewind is off, NDS_SPEC §7). */
    hidden: Set<PadKey> = emptySet(),
    /** Visible NDS screens: keys over them are drawn at 55 % (S08-01 / DESIGN_TOKENS). */
    screens: List<ScreenRect> = emptyList(),
): List<KeySlot> {
    val face = listOf(PadKey.A, PadKey.B, PadKey.X, PadKey.Y).mapNotNull { k -> layout.keys[k]?.let { Offset(it.cx * w, it.cy * h) } }
    val fc = if (face.isEmpty()) Offset.Zero else Offset(face.map { it.x }.average().toFloat(), face.map { it.y }.average().toFloat())
    val out = ArrayList<KeySlot>()
    for ((k, p) in layout.keys) {
        if (family.twoButton && (k == PadKey.L || k == PadKey.R)) continue
        if (family != LayoutFamily.NDS && (k == PadKey.X || k == PadKey.Y || k == PadKey.SWAP)) continue
        if (k in hidden) continue
        val (bw, bh) = PadSizes.of(k, landscape)
        var c = Offset(p.cx * w, p.cy * h)
        if (k == PadKey.A || k == PadKey.B || k == PadKey.X || k == PadKey.Y) c = fc + (c - fc) * layout.faceSpacing
        var a = if (k == PadKey.FF) layout.ffAlpha ?: p.alpha ?: opacity else p.alpha ?: opacity
        val vertical = k == PadKey.FF && p.vertical
        val size = if (vertical) Size(bh * dp * p.scale, bw * dp * p.scale) else Size(bw * dp * p.scale, bh * dp * p.scale)
        if (screens.any { overlaps(it, c, size) }) a = minOf(a, NdsScreens.KEY_ALPHA_OVER_SCREEN)
        out += KeySlot(k.name, k, null, c, size, a, vertical)
    }
    for (c in layout.custom) {
        val (bw, bh) = PadSizes.custom(landscape)
        val center = Offset(c.place.cx * w, c.place.cy * h)
        val size = Size(bw * dp * c.place.scale, bh * dp * c.place.scale)
        var a = c.place.alpha ?: opacity
        if (screens.any { overlaps(it, center, size) }) a = minOf(a, NdsScreens.KEY_ALPHA_OVER_SCREEN)
        out += KeySlot(c.id, null, c, center, size, a)
    }
    return out
}

private fun overlaps(r: ScreenRect, c: Offset, s: Size) =
    c.x + s.width / 2 > r.left && c.x - s.width / 2 < r.right && c.y + s.height / 2 > r.top && c.y - s.height / 2 < r.bottom

/** Animated state of every key (press depth, D-pad tilt, FF knob). */
class PadMotion(private val scope: CoroutineScope) {
    // Snapshot map: creating a key's animator on its first press must also redraw the pad (a plain HashMap
    // left the very first press of every key invisible, batch 4 follow-up).
    val press = mutableStateMapOf<String, Animatable<Float, *>>()
    var tilt by mutableStateOf(Animatable(Offset.Zero, Offset.VectorConverter))
        private set
    var dpadDirs by mutableIntStateOf(0)
    /** Knob x in px; follows the finger while dragging, springs to a stop on release. */
    var ffKnob by mutableFloatStateOf(0f)
    var ffIndex by mutableIntStateOf(0)
    var ffDragging by mutableStateOf(false)
    val down = mutableStateMapOf<String, Boolean>()

    var animated by mutableStateOf(true)
        private set
    private var springs = kotlinx.coroutines.SupervisorJob(scope.coroutineContext[kotlinx.coroutines.Job])
    private var springScope = CoroutineScope(scope.coroutineContext + springs)

    fun animations(enabled: Boolean) {
        if (enabled == animated) return
        springs.cancel()
        springs = kotlinx.coroutines.SupervisorJob(scope.coroutineContext[kotlinx.coroutines.Job])
        springScope = CoroutineScope(scope.coroutineContext + springs)
        animated = enabled
        press.clear()
        tilt = Animatable(Offset.Zero, Offset.VectorConverter)
        if (enabled) down.forEach { (key, held) -> if (held) press[key] = Animatable(1f) }
    }

    private fun anim(id: String) = press.getOrPut(id) { Animatable(0f) }

    fun keyDown(id: String) {
        if (down[id] == true) return
        down[id] = true
        // Press (owner's recording, 100 fps): critically damped, at the bottom after ~70 ms.
        if (animated) springScope.launch { anim(id).animateTo(1f, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = KEY_PRESS_STIFFNESS)) }
    }

    fun keyUp(id: String) {
        if (down[id] != true) return
        down[id] = false
        // Release: back in ~50 ms with a small overshoot (slightly brighter than rest), settled in ~150 ms.
        if (animated) springScope.launch { anim(id).animateTo(0f, spring(dampingRatio = KEY_RELEASE_DAMPING, stiffness = KEY_RELEASE_STIFFNESS)) }
    }

    /**
     * Releases every key that is still shown pressed. Used when the pad stops receiving touches while fingers are down
     * (the menu key opens the pause menu, which disables the pad, so the finger's release never arrives here).
     */
    fun releaseAll() {
        for (id in down.filterValues { it }.keys.toList()) keyUp(id)
        if (dpadDirs != 0 || tilt.targetValue != Offset.Zero) { dpadDirs = 0; tiltRelease() }
    }

    fun depth(id: String): Float = press[id]?.value ?: 0f

    fun tiltTo(v: Offset) { if (animated) springScope.launch { tilt.animateTo(v, tween(24)) } }
    fun tiltRelease() { if (animated) springScope.launch { tilt.animateTo(Offset.Zero, spring(dampingRatio = 0.42f, stiffness = 700f)) } }

    fun ffSnap(index: Int, x: Float) {
        ffIndex = index
        val from = ffKnob
        scope.launch { animate(from, x, animationSpec = spring(dampingRatio = 0.55f, stiffness = 900f)) { v, _ -> ffKnob = v } }
    }
}

@Composable
fun rememberPadMotion(): PadMotion {
    val scope = rememberCoroutineScope()
    return remember { PadMotion(scope) }
}

// A pen or mouse can intentionally move just one native pixel, including on UP.
// Keep the normal jitter filter for a finger or a device with no reported tool.
internal fun ndsDragSlop(tool: PointerType, finger: Float): Float = when (tool) {
    PointerType.Stylus, PointerType.Eraser, PointerType.Mouse -> 0f
    else -> finger
}

// A held control can cover the touch LCD, especially after a swap. A second
// pointer must not steal the direction or drag the speed slider. Only the DS
// stylus arbitration sees this list, never normal pad hit testing.
internal fun stylusBlockers(
    keys: List<KeySlot>, held: Set<String>, dpadHeld: Boolean = false, dialHeld: Boolean = false,
    outline: OutlineDpadGeometry? = null, point: Offset = Offset.Zero,
    pixelDepth: ((String) -> Float?)? = null,
    keyStyle: KeyStyle = KeyStyle.PIXEL, density: Float = 1f,
): List<KeySlot> {
    val passDpad = dpadHeld || outline != null && !outline.contains(point)
    if (held.isEmpty() && !passDpad && !dialHeld && pixelDepth == null) return keys
    return keys.filterNot {
        when (it.key) {
            PadKey.DPAD -> passDpad
            PadKey.FF -> dialHeld
            PadKey.A, PadKey.B, PadKey.X, PadKey.Y, null -> {
                val depth = pixelDepth?.invoke(it.id)
                it.id in held || depth != null && !keyStyle.capContains(it, depth, point, density)
            }
            // Include START and SELECT. Action keys such as SWAP still own their hit area.
            else -> it.id in held && it.key.bits != 0
        }
    }
}

private fun shoulderRadius(height: Float, top: Boolean, landscape: Boolean) =
    height * if (top && landscape) .10f else .32f

// Invisible hit padding must not take touches intended for the lower LCD.
// Ownership is decided once on DOWN, so dragging across a key stays a stylus stroke.
internal fun preferLowerTouch(
    keys: List<KeySlot>, p: Offset, priority: Boolean, dpadTouch: Boolean = true, landscape: Boolean = false,
) =
    priority || keys.none { k ->
        when {
            k.alpha <= 0f || !dpadTouch && k.key == PadKey.DPAD -> false
            k.round -> (p - k.center).getDistance() <= min(k.size.width, k.size.height) / 2f
            k.key == PadKey.FF -> {
                // In drawFfDialFlat the knob and its shadow end at +15.25 of
                // 40 units. Leave the clear outer strip to the LCD, including
                // after the dial's -90 degree rotation. Keep ticks and labels.
                val depth = if (k.vertical) p.x - k.center.x else p.y - k.center.y
                k.rect.contains(p) && depth <= min(k.size.width, k.size.height) * (16f / 40f)
            }
            k.key == PadKey.L || k.key == PadKey.R -> {
                // The shoulder's transparent corners and shadow are not part of its cap.
                val r = shoulderRadius(k.size.height, p.y < k.center.y, landscape)
                val dx = max(0f, abs(p.x - k.center.x) - (k.size.width * .5f - r))
                val dy = max(0f, abs(p.y - k.center.y) - (k.size.height * .5f - r))
                dx * dx + dy * dy <= r * r
            }
            k.key == PadKey.SELECT || k.key == PadKey.START || k.key == PadKey.SWAP -> {
                // drawPill has semicircular ends. The four corners of the slot
                // still show the touch LCD and must not trigger a screen swap.
                val r = k.size.height / 2f
                val dx = max(0f, abs(p.x - k.center.x) - (k.size.width / 2f - r))
                val dy = p.y - k.center.y
                dx * dx + dy * dy <= r * r
            }
            else -> k.rect.contains(p)
        }
    }

/** Which buttons a finger at [p] presses (INPUT_SPEC §3): enlarged zones, nearest wins, A+B together in between. */
fun hitTest(slots: List<KeySlot>, p: Offset, dp: Float): List<KeySlot> {
    val extra = 12f * dp
    // A + B together (INPUT_SPEC §3.3): a finger on the band between the two keys presses both.
    val ka = slots.firstOrNull { it.key == PadKey.A }
    val kb = slots.firstOrNull { it.key == PadKey.B }
    if (ka != null && kb != null) {
        val ab = kb.center - ka.center
        val len2 = ab.x * ab.x + ab.y * ab.y
        if (len2 > 0f) {
            val t = ((p - ka.center).x * ab.x + (p - ka.center).y * ab.y) / len2
            val closest = ka.center + ab * t
            val band = min(ka.size.width, kb.size.width) * 0.32f
            if (t in 0.3f..0.7f && hypot(p.x - closest.x, p.y - closest.y) <= band) return listOf(ka, kb)
        }
    }
    val cands = slots.filter { s ->
        if (s.key == PadKey.FF) return@filter false
        if (s.round) hypot(p.x - s.center.x, p.y - s.center.y) <= min(s.size.width, s.size.height) / 2f + extra
        else s.rect.inflate(extra).contains(p)
    }
    if (cands.isEmpty()) return emptyList()
    fun score(s: KeySlot) = hypot(p.x - s.center.x, p.y - s.center.y) / (max(s.size.width, s.size.height) / 2f)
    val sorted = cands.sortedBy(::score)
    val a = sorted.firstOrNull { it.key == PadKey.A }
    val b = sorted.firstOrNull { it.key == PadKey.B }
    if (a != null && b != null && abs(score(a) - score(b)) < 0.35f) return listOf(a, b)
    return listOf(sorted.first())
}

/** D-pad bits for a finger offset (dx, dy) from the disc centre; [diagonal] = 8-way (F-INP-10 off by default). */
fun dpadBits(dx: Float, dy: Float, radius: Float, diagonal: Boolean): Int {
    if (hypot(dx, dy) < radius * 0.22f) return 0
    val ang = Math.toDegrees(atan2(-dy.toDouble(), dx.toDouble())).let { if (it < 0) it + 360 else it }
    return if (diagonal) {
        when (((ang + 22.5) / 45.0).toInt() % 8) {
            0 -> Buttons.RIGHT
            1 -> Buttons.RIGHT or Buttons.UP
            2 -> Buttons.UP
            3 -> Buttons.UP or Buttons.LEFT
            4 -> Buttons.LEFT
            5 -> Buttons.LEFT or Buttons.DOWN
            6 -> Buttons.DOWN
            else -> Buttons.DOWN or Buttons.RIGHT
        }
    } else {
        when (((ang + 45.0) / 90.0).toInt() % 4) {
            0 -> Buttons.RIGHT
            1 -> Buttons.UP
            2 -> Buttons.LEFT
            else -> Buttons.DOWN
        }
    }
}

/** Ids of the keys the pad currently shows pressed (read by device tests; not announced by accessibility). */
val PadPressed = SemanticsPropertyKey<Set<String>>("PadPressed")
var SemanticsPropertyReceiver.padPressed by PadPressed

/** Callbacks from the pad. */
class PadEvents(
    val onButtons: (Int) -> Unit,
    val onMenu: () -> Unit,
    val onRewind: () -> Unit,
    val onSpeed: (Int) -> Unit,
    val onSwap: () -> Unit = {},
    val preferStylus: (Offset, List<KeySlot>) -> Boolean = { _, _ -> false },
    /** E3-C: a locked function key was used (the fast-forward dial pushed past its allowed stop): show why. */
    val onLocked: (PadKey) -> Unit = {},
    /**
     * A finger that went down on no key (keys have priority, INPUT_SPEC §2.3): [phase] 0 = down, 1 = move,
     * 2 = up, 3 = cancelled. Each pointer is reported until it lifts, also when it slides over keys.
     */
    val onFreePointer: (id: Long, x: Float, y: Float, phase: Int, tool: PointerType) -> Unit = { _, _, _, _, _ -> },
    /**
     * X-PLAY-01 (E3-A): the menu key as a gesture instead of [onMenu] on press. [phase] 0 = down, 1 = move, 2 = up,
     * 3 = cancelled (the pad stopped receiving touches). The finger on the menu key never presses another key, also when
     * it slides over one, and its movement is reported for the quick menu's hold & slide. Null = [onMenu] on press.
     */
    val onMenuGesture: ((phase: Int, x: Float, y: Float, t: Long) -> Unit)? = null,
    /** E3-G: a new finger landed on a locked key ([KeyLocks] target id; "DPAD" = the D-pad with locked directions). */
    val onLockTouched: (String) -> Unit = {},
    /** E3-G picker: a lockable target was tapped (slot id or a D-pad direction id). */
    val onLockPick: (String) -> Unit = {},
    /**
     * E3-H input display: the slots under a finger and the finger's D-pad directions, reported only when they change.
     * Read-only for the display; null = nobody listens (no work at all).
     */
    val onTouchState: ((fingers: Set<String>, dirs: Int) -> Unit)? = null,
    /** P6: the game buttons of held / locked turbo keys (pulsed by the core on the emulated frame clock). */
    val onTurbo: (Int) -> Unit = {},
) {
    // Outside the constructor to preserve the pad's callback ABI.
    internal var onCancelInput: (() -> Unit)? = null
    internal var inputEpoch = 0
}

/**
 * The interactive pad over the whole screen. Every pointer is tracked on its own (≥ 5 fingers); a
 * finger that starts on the D-pad keeps steering it even slightly outside the disc; button fingers
 * may slide from key to key. Holding a turbo key pulses its buttons on the emulated frame clock (TurboClock).
 */
@Composable
fun VirtualPad(
    layout: PadLayout,
    family: LayoutFamily,
    platform: Platform,
    landscape: Boolean,
    opacity: Float,
    diagonal: Boolean,
    vibrate: Int,
    speedIndex: Int,
    events: PadEvents,
    modifier: Modifier = Modifier,
    showHitZones: Boolean = false,
    enabled: Boolean = true,
    hiddenKeys: Set<PadKey> = emptySet(),
    /** P6: vibration level of the function keys (menu, rewind, NDS swap); 0 = none. */
    vibrateFunc: Int = vibrate,
    screens: List<ScreenRect> = emptyList(),
    swapLabel: String = "⇅",
    /** Batch 5 preset D: classic cross pad instead of the disc (same hit area and press feedback). */
    crossDpad: Boolean = false,
    /** Batch 6: D-pad and key style from the settings (F-INP-02 / F-INP-03); default = GooseyArc disc + mechanical keys. */
    skin: PadSkin = PadSkin(),
    /**
     * E3-A: the quick menu is open. Only the menu finger keeps being reported; every key springs back and no game key is
     * pressed (the menu gesture and the game input are separate).
     */
    menuCapture: Boolean = false,
    /** E3-C anti-mis-touch: keys drawn with their lock mark (their functions are refused by the game screen's check). */
    lockedKeys: Set<PadKey> = emptySet(),
    /** E3-C: highest dial stop the finger can reach (speed locked = the current stop; lowering is always possible). */
    ffMax: Int = FF_STOPS.size - 1,
    /** E3-G key lock: targets held without a finger ([KeyLocks]); drawn pressed with the hold mark. */
    locks: Set<String> = emptySet(),
    /** E3-G picker open: taps choose lock targets (no game input); the set is what is chosen so far. Null = closed. */
    lockPick: Set<String>? = null,
    /** The game takes input now (not held): locks are sent again when it comes back, since input sent while held is dropped. */
    live: Boolean = true,
    /** X-MOTION-03: tilt mode on — the D-pad slot shows the glass container ([GlassView]) instead of the disc. */
    glass: GlassView? = null,
    /** X-MOTION-01: false in the pure glass mode (the container takes no finger); mixed mode keeps the touch D-pad. */
    dpadTouch: Boolean = true,
    /** X-STUDIO-01: key stickers by key id (drawn with the key: same press, opacity and shape). */
    keyStickers: Map<String, KeySticker> = emptyMap(),
    buttonAnimations: Boolean = true,
) {
    val motion = rememberPadMotion()
    androidx.compose.runtime.SideEffect { motion.animations(buttonAnimations) }
    val dpadTouchNow by rememberUpdatedState(dpadTouch)
    val outlineDpad by rememberUpdatedState(
        family == LayoutFamily.NDS && skin.displayedDpad(crossDpad, glass != null) == DpadStyle.OUTLINE
    )
    // Visible Studio stickers can fill the entire round cap, including the
    // gaps. Sample the animation only on DOWN, never during a stroke.
    val faceStyle by rememberUpdatedState(skin.keys)
    val faceDepth by rememberUpdatedState<((String) -> Float?)?>(
        if (family == LayoutFamily.NDS && skin.keys != KeyStyle.GOOSEY) { id ->
            if (keyStickers[id]?.layer?.hidden == false) null else motion.depth(id)
        } else null
    )
    val ffLimit by rememberUpdatedState(ffMax)
    val rewindLock by animateShackle(PadKey.REWIND in lockedKeys)
    val ffLock by animateShackle(PadKey.FF in lockedKeys)
    val capture by rememberUpdatedState(menuCapture)
    LaunchedEffect(menuCapture) { if (menuCapture) motion.releaseAll() }
    val measurer = rememberTextMeasurer(16)
    // LR-1: each shoulder is kept in its own small layer, redrawn only when it changes (see [ShoulderLayers]).
    val graphics = LocalGraphicsContext.current
    val shoulderLayers = remember(graphics) { ShoulderLayers(graphics) }
    DisposableEffect(shoulderLayers) { onDispose { shoulderLayers.release() } }
    val ctx = LocalContext.current
    val vib = remember { vibrator(ctx) }
    val ev by rememberUpdatedState(events)
    val diag by rememberUpdatedState(diagonal)
    val vibLevel by rememberUpdatedState(vibrate)
    val funcLevel by rememberUpdatedState(vibrateFunc)
    var slots by remember { mutableStateOf(emptyList<KeySlot>()) }
    var turboHeld by remember { mutableIntStateOf(0) }
    var normalBits by remember { mutableIntStateOf(0) }
    // E3-G: locks act like fingers that never lift (turbo keys keep pulsing); they are added to the fingers' bits.
    val locksNow by rememberUpdatedState(locks)
    val picking by rememberUpdatedState(lockPick != null)
    val fingerIds = remember { HashSet<String>() }
    var fingerDirs by remember { mutableIntStateOf(0) }
    val lockPair = lockedBits(locks, slots.map { it.ref })
    val lockSteady by rememberUpdatedState(lockPair.first)
    val lockTurbo by rememberUpdatedState(lockPair.second)
    val lastTouch = remember { arrayOf<Any?>(null, -1) }
    fun emit() {
        ev.onButtons(normalBits or lockSteady)
        ev.onTurbo(turboHeld or lockTurbo)
        val cb = ev.onTouchState ?: return
        if (lastTouch[1] != fingerDirs || lastTouch[0] != fingerIds) {
            val f = fingerIds.toSet(); lastTouch[0] = f; lastTouch[1] = fingerDirs; cb(f, fingerDirs)
        }
    }

    LaunchedEffect(speedIndex) { motion.ffIndex = speedIndex }
    // Turbo ("连点", F-INP-05): the pad only says which turbo buttons are held (finger or lock); the core thread pulses
    // them on the emulated frame clock (P6, TurboClock), so the display rate plays no part.
    // A lock set or released outside a touch (picker confirmed, bar "全部解除", pause …): show it and send it at once.
    LaunchedEffect(locks, slots, live) {
        val lockedKeys = locks.filter { it !in KeyLocks.DIRS }
        for (s in slots) {
            if (s.id in lockedKeys) motion.keyDown(s.id)
            else if (motion.down[s.id] == true && s.id !in fingerIds && s.key != PadKey.DPAD && s.key != PadKey.FF) motion.keyUp(s.id)
        }
        motion.dpadDirs = fingerDirs or lockPair.first.let { b -> KeyLocks.DIRS.values.fold(0) { a, d -> a or (b and d) } }
        emit()
    }

    Canvas(
        // Own layer: the pad is re-recorded only when a key, its motion or the layout changes, not on every game frame.
        modifier.fillMaxSize().graphicsLayer().testTag("virtualPad").semantics { padPressed = motion.down.filterValues { it }.keys.toSet() }.pointerInput(enabled, family, landscape, events.inputEpoch) {
            if (!enabled) return@pointerInput
            val owner = HashMap<PointerId, List<String>>() // pointer → ids it holds
            val dpadPointer = arrayOfNulls<PointerId>(1)
            var ffPointer: PointerId? = null
            var ffRefused = false // E3-C: the hint for a locked dial is shown once per press
            var menuPointer: PointerId? = null
            val free = HashSet<PointerId>() // fingers that started on no key (NDS stylus candidates)
            try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    // Compose translates ACTION_CANCEL to consumed releases. Drop the unobserved
                    // gesture before emitting zero, which would otherwise commit it as a short tap.
                    val cancelled = event.changes.none { it.pressed } &&
                        event.changes.any { it.previousPressed && it.isConsumed }
                    val current = slots
                    val dpad = current.firstOrNull { it.key == PadKey.DPAD }
                    val ff = current.firstOrNull { it.key == PadKey.FF }
                    for (c in event.changes) {
                        val id = c.id
                        if (c.pressed && !c.previousPressed) {
                            val outline = if (outlineDpad && dpad != null)
                                OutlineDpadGeometry(dpad, motion.tilt.value, density) else null
                            if (!capture && !picking && ev.preferStylus(c.position,
                                stylusBlockers(current, fingerIds, dpadPointer[0] != null,
                                    ffPointer != null || (ff != null && ffGap(ff, c.position, ffKnobX(ff, motion))),
                                    outline, c.position, faceDepth, faceStyle, density))) {
                                free += id
                                ev.onFreePointer(id.value, c.position.x, c.position.y, 0, c.type)
                                c.consume()
                                continue
                            }
                            // New finger.
                            val menuHit = if (ev.onMenuGesture != null && menuPointer == null && !picking) hitTest(current, c.position, density).firstOrNull { it.key == PadKey.MENU } else null
                            if (menuHit != null) {
                                menuPointer = id
                                if (!capture) { motion.keyDown(menuHit.id); if (funcLevel > 0) vib?.buzz(funcLevel) }
                                ev.onMenuGesture?.invoke(0, c.position.x, c.position.y, c.uptimeMillis)
                            } else if (picking) {
                                // E3-G picker: a tap chooses a lock target; nothing reaches the game
                                if (dpad != null && hypot(c.position.x - dpad.center.x, c.position.y - dpad.center.y) <= dpad.size.width / 2f + 12f * density) {
                                    val dir = KeyLocks.dirOf(dpadBits(c.position.x - dpad.center.x, c.position.y - dpad.center.y, dpad.size.width / 2f, false))
                                    if (dir != null) ev.onLockPick(dir)
                                } else hitTest(current, c.position, density).firstOrNull { KeyLocks.lockable(it.key, it.custom) }?.let { ev.onLockPick(it.id) }
                            } else if (capture) {
                                // the quick menu is open: no new finger presses a game key
                            } else if (!dpadTouchNow && dpad != null && hypot(c.position.x - dpad.center.x, c.position.y - dpad.center.y) <= dpad.size.width / 2f + 12f * density) {
                                // glass mode: the container is display only (directions come from the tilt)
                            } else if (dpad != null && hypot(c.position.x - dpad.center.x, c.position.y - dpad.center.y) <= dpad.size.width / 2f + 12f * density) {
                                dpadPointer[0] = id
                                motion.keyDown(dpad.id)
                                if (vibLevel > 0) vib?.buzz(vibLevel)
                                if (KeyLocks.DIRS.keys.any { it in locksNow }) ev.onLockTouched("DPAD")
                            } else if (ff != null && ff.rect.inflate(10f * density).contains(c.position)) {
                                ffPointer = id
                                ffRefused = false
                                motion.ffDragging = true
                            } else {
                                val hit = hitTest(current, c.position, density).map { it.id }
                                if (hit.isEmpty()) { free += id; ev.onFreePointer(id.value, c.position.x, c.position.y, 0, c.type) }
                                else { owner[id] = hit; for (h in hit) if (h in locksNow) ev.onLockTouched(h) }
                            }
                            c.consume()
                        } else if (c.pressed) {
                            if (id == menuPointer) ev.onMenuGesture?.invoke(1, c.position.x, c.position.y, c.uptimeMillis)
                            else if (id in free) ev.onFreePointer(id.value, c.position.x, c.position.y, 1, c.type)
                            // A new handler may receive MOVE with the previous epoch's pointer
                            // history. Only a fresh DOWN may claim a key in this NDS layout.
                            else if ((family != LayoutFamily.NDS || id in owner) && id != dpadPointer[0] &&
                                id != ffPointer && !capture && !picking) owner[id] = hitTest(current, c.position, density).map { it.id }
                            c.consume()
                        } else if (!c.pressed && c.previousPressed) {
                            if (id == menuPointer) {
                                menuPointer = null
                                current.firstOrNull { it.key == PadKey.MENU }?.let { motion.keyUp(it.id) }
                                // A cancelled gesture (ACTION_CANCEL: the system took the touch away) reaches us as a release
                                // that is already consumed; it must never run the selected quick function.
                                ev.onMenuGesture?.invoke(if (c.isConsumed) 3 else 2, c.position.x, c.position.y, c.uptimeMillis)
                            }
                            if (id == dpadPointer[0]) { dpadPointer[0] = null; motion.keyUp(PadKey.DPAD.name); motion.tiltRelease(); fingerDirs = 0; motion.dpadDirs = KeyLocks.DIRS.filterKeys { it in locksNow }.values.fold(0) { a, d -> a or d } }
                            if (id == ffPointer) {
                                ffPointer = null; motion.ffDragging = false
                                ff?.let { val i = ffStopIndex(it, ffAxis(it, c.position)).coerceAtMost(maxOf(ffLimit, 0)); motion.ffSnap(i, ffStopX(it, i)); ev.onSpeed(i) }
                            }
                            owner.remove(id)
                            if (free.remove(id)) ev.onFreePointer(id.value, c.position.x, c.position.y, if (c.isConsumed) 3 else 2, c.type)
                            c.consume()
                        }
                        // D-pad follows its finger.
                        if (id == dpadPointer[0] && c.pressed && dpad != null && !capture) {
                            val r = dpad.size.width / 2f
                            val dx = c.position.x - dpad.center.x
                            val dy = c.position.y - dpad.center.y
                            val d = hypot(dx, dy).coerceAtLeast(1f)
                            val k = min(d, r) / d
                            motion.tiltTo(Offset(dx * k / r, dy * k / r))
                            fingerDirs = dpadBits(dx, dy, r, diag)
                            motion.dpadDirs = fingerDirs
                        }
                        if (id == ffPointer && c.pressed && ff != null) {
                            val raw = ffAxis(ff, c.position)
                            val top = ffLimit.coerceIn(0, FF_STOPS.size - 1)
                            if (!ffRefused && top < FF_STOPS.size - 1 && ffStopIndex(ff, raw) > top) { ffRefused = true; ev.onLocked(PadKey.FF) }
                            val x = raw.coerceIn(ffStopX(ff, 0), ffStopX(ff, top))
                            motion.ffKnob = x
                            val i = ffStopIndex(ff, x)
                            if (i != motion.ffIndex) { motion.ffIndex = i; ev.onSpeed(i) }
                        }
                    }
                    if (cancelled) ev.onCancelInput?.invoke()
                    if (event.type == PointerEventType.Release && event.changes.none { it.pressed }) {
                        owner.clear()
                        for (f in free) ev.onFreePointer(f.value, 0f, 0f, 3, PointerType.Unknown)
                        free.clear()
                    }
                    // Resolve key states.
                    val fingers = if (capture || picking) emptySet() else owner.values.flatten().toSet()
                    fingerIds.clear(); fingerIds.addAll(fingers)
                    // locked keys count as held (drawn pressed); their bits come from the locks, not from here
                    val held = fingers + locksNow.filter { it !in KeyLocks.DIRS }
                    if ((capture || picking) && dpadPointer[0] != null) { dpadPointer[0] = null; motion.keyUp(PadKey.DPAD.name); motion.tiltRelease(); fingerDirs = 0; motion.dpadDirs = 0 }
                    var bits = fingerDirs
                    var turbo = 0
                    for (s in current) {
                        if (s.key == PadKey.DPAD || s.key == PadKey.FF) continue
                        if (s.key == PadKey.MENU && ev.onMenuGesture != null) continue // drawn by the menu finger above, never a game key
                        val isDown = s.id in held
                        val was = motion.down[s.id] == true
                        if (isDown && !was) {
                            motion.keyDown(s.id)
                            val lv = if (s.key == PadKey.MENU || s.key == PadKey.REWIND || s.key == PadKey.SWAP) funcLevel else vibLevel
                            if (lv > 0) vib?.buzz(lv)
                            when (s.key) {
                                PadKey.MENU -> ev.onMenu()
                                PadKey.REWIND -> ev.onRewind()
                                PadKey.SWAP -> ev.onSwap()
                                else -> Unit
                            }
                        } else if (!isDown && was) motion.keyUp(s.id)
                        if (s.id in fingers) {
                            if (s.custom?.kind == CustomKind.TURBO) turbo = turbo or s.custom.bits
                            else bits = bits or (s.key?.bits ?: s.custom?.bits ?: 0)
                        }
                    }
                    normalBits = bits
                    if (turbo != turboHeld) turboHeld = turbo
                    emit()
                }
            }
            } finally {
                // Input disabled (menu opened) or the pad left the screen: release every stylus finger.
                ev.onCancelInput?.invoke()
                for (f in free) ev.onFreePointer(f.value, 0f, 0f, 3, PointerType.Unknown)
                free.clear()
                if (menuPointer != null) { menuPointer = null; ev.onMenuGesture?.invoke(3, 0f, 0f, 0L) }
                // Keys held at that moment (at least the menu key itself) never see their finger lift: spring them back
                // and release their game input, so nothing stays pressed when the pad comes back.
                motion.releaseAll()
                if (ffPointer != null) { motion.ffDragging = false; slots.firstOrNull { it.key == PadKey.FF }?.let { motion.ffSnap(motion.ffIndex, ffStopX(it, motion.ffIndex)) } }
                if (turboHeld != 0) turboHeld = 0
                normalBits = 0; fingerDirs = 0; fingerIds.clear()
                ev.onButtons(0)
                ev.onTurbo(0)
                if (lastTouch[0] != null) { lastTouch[0] = emptySet<String>(); lastTouch[1] = 0; ev.onTouchState?.invoke(emptySet(), 0) }
            }
        },
    ) {
        val s = resolveSlots(layout, family, landscape, size.width, size.height, density, opacity, hiddenKeys, screens)
        if (s != slots) {
            slots = s
            s.firstOrNull { it.key == PadKey.FF }?.let { ff -> if (!motion.ffDragging) motion.ffKnob = ffStopX(ff, motion.ffIndex) }
        }
        for (k in s) drawKey(k, motion, measurer, platform, landscape, swapLabel = swapLabel, crossDpad = crossDpad, skin = skin, shoulders = shoulderLayers, glass = glass, stickers = keyStickers)
        // E3-G: hold marks on locked keys; in the picker, keys that cannot be locked are dimmed and chosen ones marked.
        if (lockPick != null) drawLockPicker(s, lockPick, platform)
        else if (locks.isNotEmpty()) drawHoldMarks(s, locks, platform)
        for (k in s) when (k.key) {
            PadKey.REWIND -> if (rewindLock > 0f) drawLockClasp(k, rewindLock)
            PadKey.FF -> if (ffLock > 0f) drawLockClamps(k, motion, ffLock)
            else -> Unit
        }
        if (showHitZones) for (k in s) {
            if (k.key == PadKey.FF) continue
            val extra = 12f * density
            if (k.round) drawCircle(Color(0x55F2A33A), radius = min(k.size.width, k.size.height) / 2f + extra, center = k.center, style = Stroke(1.5f * density))
            else drawRect(Color(0x55F2A33A), topLeft = k.rect.inflate(extra).topLeft, size = k.rect.inflate(extra).size, style = Stroke(1.5f * density))
        }
    }
}


/**
 * Position of [p] along the dial's track, in the dial's own (horizontal) frame: x for the original dial; for the upright
 * dial (rotated a quarter turn, 1× at the bottom) the distance upwards from the centre, so every stop, snap and knob
 * position is computed exactly as for the original.
 */
fun ffAxis(ff: KeySlot, p: Offset): Float = if (ff.vertical) ff.center.x + (ff.center.y - p.y) else p.x

/** Stop 1 and stop 8 x positions (in the dial's own frame): stops are 26 dp apart (S04-01), centred in the dial. */
fun ffTrack(ff: KeySlot): Pair<Float, Float> {
    val u = minOf(ff.size.width, ff.size.height) / 40f
    return (ff.center.x - 52f * u) to (ff.center.x + 52f * u)
}

fun ffStopX(ff: KeySlot, i: Int): Float {
    val (l, r) = ffTrack(ff)
    return l + (r - l) * i / (FF_STOPS.size - 1)
}

private fun ffKnobX(ff: KeySlot, motion: PadMotion?): Float =
    motion?.ffKnob?.takeIf { it != 0f } ?: ffStopX(ff, motion?.ffIndex ?: 0)

// Transparent gaps below the track on the touch LCD. Use the actual
// animated knob location, even while it is snapping between stops.
internal fun ffGap(ff: KeySlot, p: Offset, knobX: Float): Boolean {
    if (!ff.rect.contains(p)) return false
    val u = min(ff.size.width, ff.size.height) / 40f
    val depth = (if (ff.vertical) p.x - ff.center.x else p.y - ff.center.y) / u
    if (depth <= 9f) return false // rail and lower lip
    val x = ffAxis(ff, p)
    val dx = max(0f, abs(x - knobX) / u - 1.5f)
    val dy = max(0f, depth - 8.75f)
    if (dx * dx + dy * dy <= 6.5f * 6.5f) return false // rounded knob with shadow
    val tick = (x - ffStopX(ff, ffStopIndex(ff, x))) / u
    val offset = depth - 13.3f
    return tick * tick + offset * offset > 1.3f * 1.3f
}

fun ffStopIndex(ff: KeySlot, x: Float): Int {
    val (l, r) = ffTrack(ff)
    return (((x - l) / (r - l)) * (FF_STOPS.size - 1)).roundToInt().coerceIn(0, FF_STOPS.size - 1)
}

// ---------------------------------------------------------------- drawing

private val keyFace = Color(0xFF2B3036)
private val keyFaceDark = Color(0xFF1C2127)
private val grooveDark = Color(0xFF0D1116)
private val keyText = Color(0xFFE6E8EB)
private val arrowIdle = Color(0xFFB4BAC1)

/**
 * E3-C lock mark of a round function key (the rewind key): the gold arc clasp on the upper rim, set into the frame —
 * the key is the lock body. Drawing only; the touch area is unchanged.
 */
fun DrawScope.drawLockClasp(k: KeySlot, t: Float) {
    val r = min(k.size.width, k.size.height) / 2f
    drawKeyLock(k.center, r, t)
}

/**
 * E3-C lock mark of the fast-forward dial: two gold clamps gripping the knob where it really is (following its
 * position and the dial's direction). The dial itself is drawn exactly as accepted; only the clamps are added.
 */
fun DrawScope.drawLockClamps(k: KeySlot, motion: PadMotion?, t: Float) {
    fun flat(f: KeySlot) {
        val u = f.size.height / 40f
        val cy = f.center.y + 3f * u
        val kx = ffKnobX(f, motion)
        drawDialClamps(kx, cy, u, t)
    }
    if (k.vertical) rotate(-90f, pivot = k.center) { flat(k.copy(size = Size(k.size.height, k.size.width), vertical = false)) }
    else flat(k)
}

/** Draws one key with its current motion state. Also used by the layout editor and the insert animation. */
fun DrawScope.drawKey(k: KeySlot, motion: PadMotion?, measurer: TextMeasurer, platform: Platform, landscape: Boolean, selected: Boolean = false, swapLabel: String = "⇅", crossDpad: Boolean = false, skin: PadSkin = PadSkin(), shoulders: ShoulderLayers? = null, glass: GlassView? = null, stickers: Map<String, KeySticker> = emptyMap()) {
    val a = k.alpha.coerceIn(0f, 1f)
    val p = motion?.depth(k.id) ?: 0f
    // STUDIO-1: with a sticker the key draws without its letter; the sticker (and the letter, if kept) go on top
    val st = stickers[k.id]
    fun lbl(s: String) = if (st != null) "" else s
    val dpad = if (k.key == PadKey.DPAD) skin.displayedDpad(crossDpad, glass != null) else null
    when {
        k.key == PadKey.DPAD && glass != null -> drawGlassContainer(k.center, k.size.width / 2f, glass, platform, a)
        dpad == DpadStyle.CROSS -> drawDpadCross(k, motion, platform, a)
        dpad == DpadStyle.GOOSEY -> drawDpad(k, motion, platform, a)
        dpad != null -> drawDpadStyle(dpad, k, motion, platform, a)
        skin.keys != KeyStyle.GOOSEY && (k.key == PadKey.A || k.key == PadKey.B || k.key == PadKey.X || k.key == PadKey.Y) ->
            drawStyledKey(skin.keys, k, p, a, measurer, lbl(k.key.label), platform)
        skin.keys != KeyStyle.GOOSEY && k.key == null && k.custom != null -> drawStyledKey(skin.keys, k, p, a, measurer, lbl(k.custom.shown), platform)
        k.key == PadKey.FF -> drawFfDial(k, motion, measurer, platform, a)
        k.key == PadKey.A -> drawRoundKey(k, p, a, measurer, lbl("A"), GaColors.platformAccent(platform), true)
        k.key == PadKey.B || k.key == PadKey.X || k.key == PadKey.Y -> drawRoundKey(k, p, a, measurer, lbl(k.key.label), keyFace, false)
        k.key == PadKey.MENU -> drawRoundKey(k, p, a, measurer, lbl("☰"), Color(0xFF20262D), false, small = true)
        k.key == PadKey.REWIND -> drawFlatKey(k, p, a, measurer)
        k.key == PadKey.L || k.key == PadKey.R -> if (shoulders != null) shoulders.draw(this, k, p, a, measurer, landscape) else drawShoulder(k, p, a, measurer, landscape)
        k.key == PadKey.SELECT || k.key == PadKey.START -> drawPill(k, p, a, measurer, label = lbl(k.key.label))
        // ⇅ "交换位置 / 切换主屏 / 查看下屏": a pill tinted with the NDS purple (S08-01, measured #37384F face).
        k.key == PadKey.SWAP -> drawPill(k, p, a, measurer, label = lbl(swapLabel), tint = GaColors.platformAccent(Platform.NDS))
        // Keys added in the editor (single / turbo / combo) follow the current key style exactly like B.
        k.custom != null -> drawRoundKey(k, p, a, measurer, lbl(k.custom.shown), keyFace, false)
    }
    if (st != null) drawKeySticker(k, p, a, st, measurer, keyLabelOf(k, swapLabel))
    if (motion?.animated == false && motion.down[k.id] == true && k.key != PadKey.DPAD && k.key != PadKey.FF) {
        drawHeldOutline(k, a)
    }
    if (selected) {
        val r = k.rect.inflate(6f * density)
        drawRoundRect(GaColors.Accent, topLeft = r.topLeft, size = r.size, cornerRadius = CornerRadius(12f * density), style = Stroke(2f * density))
    }
}

internal fun DrawScope.drawHeldOutline(k: KeySlot, a: Float) {
    val r = k.rect
    drawRoundRect(GaColors.Accent.copy(alpha = a), topLeft = r.topLeft, size = r.size,
        cornerRadius = CornerRadius(r.size.minDimension * 0.45f), style = Stroke(2f * density))
}

/** Mechanical round key in a sunken well (INPUT_SPEC §4.2 #7). [tinted] = A key in the platform colour. */
private fun DrawScope.drawRoundKey(k: KeySlot, p: Float, a: Float, m: TextMeasurer, label: String, base: Color, tinted: Boolean, small: Boolean = false) {
    val r = min(k.size.width, k.size.height) / 2f
    val c = k.center
    val pc = p.coerceIn(-0.25f, 1f)
    // Well (outer groove) — fixed.
    drawCircle(Color(0xFF0B0F13).copy(alpha = a), radius = r * 1.06f, center = c)
    drawCircle(Color(0xFF1A1F25).copy(alpha = a), radius = r * 1.02f, center = c + Offset(0f, r * 0.04f), style = Stroke(r * 0.05f))
    // Shadow pulls in as the key goes down.
    drawCircle(Color.Black.copy(alpha = 0.45f * a * (1f - pc.coerceAtLeast(0f))), radius = r * 0.93f, center = c + Offset(0f, r * 0.10f * (1f - pc)))
    val face = pressedFace(if (tinted) shade(base, 0.52f) else base, pc)
    val capR = r * (0.90f - 0.04f * pc)
    val cc = c + Offset(0f, r * 0.05f * pc)
    drawCircle(
        Brush.radialGradient(listOf(lighten(face, 0.18f * (1f - 0.6f * pc.coerceAtLeast(0f))), face, shade(face, 0.75f)), center = cc - Offset(capR * 0.3f, capR * 0.35f), radius = capR * 1.5f).let { it },
        radius = capR, center = cc, alpha = a,
    )
    // Upper-left elliptical highlight, dims when pressed.
    // Highlight is almost gone at the bottom of the stroke (recording).
    val hl = (0.55f * (1f - 0.9f * pc.coerceAtLeast(0f))).coerceIn(0f, 1f)
    translate(cc.x - capR * 0.32f, cc.y - capR * 0.55f) {
        scale(1f, 0.55f, pivot = Offset.Zero) { drawCircle(Color.White.copy(alpha = hl * 0.55f * a), radius = capR * 0.36f, center = Offset.Zero) }
    }
    // Labels of added keys ("A+B", "连A") are scaled down to fit the cap; single letters keep the A/B size.
    val fit = if (label.length <= 1) 1f else (1.8f / label.length).coerceIn(0.5f, 0.85f)
    val ink = pressedFace(keyText, pc * 0.6f).copy(alpha = a)
    val t = fitText(m, label, TextStyle(color = ink, fontSize = (capR * (if (small) 0.75f else 1.05f) * fit / density / fontScale).sp, fontWeight = FontWeight.Bold), capR * 1.62f)
    drawText(t, topLeft = cc - Offset(t.size.width / 2f, t.size.height / 2f))
}

/**
 * Rewind key, "平圆点" (INPUT_SPEC §4.2 #7, S04-01 / S04-07 measured): a dark disc flush with the body
 * inside a fine light ring, with a thick light-grey counter-clockwise arrow drawn as a path (no font
 * glyph). When pressed the whole disc sinks: it shrinks slightly and darkens, the ring stays.
 */
private fun DrawScope.drawFlatKey(k: KeySlot, p: Float, a: Float, m: TextMeasurer) {
    val r = min(k.size.width, k.size.height) / 2f
    val pc = p.coerceIn(-0.25f, 1f)
    val c = k.center
    // Seat and fine outer ring.
    drawCircle(Color(0xFF0A0D11).copy(alpha = a), radius = r * 1.04f, center = c)
    drawCircle(Color(0xFF2E343C).copy(alpha = a), radius = r * 0.93f, center = c, style = Stroke(r * 0.05f))
    // Face: sinks as a whole.
    val fr = r * (0.86f - 0.04f * pc.coerceAtLeast(0f))
    val fc = c + Offset(0f, r * 0.03f * pc)
    val dark = 1f - 0.25f * pc.coerceAtLeast(0f)
    drawCircle(
        Brush.radialGradient(listOf(Color(0xFF222830).copy(alpha = a), Color(0xFF15191E).copy(alpha = a)), center = fc - Offset(fr * 0.3f, fr * 0.35f), radius = fr * 1.4f),
        radius = fr, center = fc,
    )
    if (dark < 1f) drawCircle(Color.Black.copy(alpha = (1f - dark) * a), radius = fr, center = fc)
    // Counter-clockwise arrow: arc from the top, round the left and bottom, up the right side; head at the upper right.
    val ar = fr * 0.50f
    val sw = fr * 0.17f
    val ink = Color(0xFFC3C8CE).copy(alpha = a * (1f - 0.25f * pc.coerceAtLeast(0f)))
    drawArc(ink, startAngle = -95f, sweepAngle = -295f, useCenter = false, topLeft = fc - Offset(ar, ar), size = Size(ar * 2, ar * 2), style = Stroke(sw, cap = StrokeCap.Butt))
    val endA = Math.toRadians(-30.0)
    val end = fc + Offset((kotlin.math.cos(endA) * ar).toFloat(), (kotlin.math.sin(endA) * ar).toFloat())
    val dir = Math.toRadians(-120.0) // tangent of the counter-clockwise travel at the arc's end
    val ux = kotlin.math.cos(dir).toFloat(); val uy = kotlin.math.sin(dir).toFloat()
    val head = fr * 0.36f
    val tip = end + Offset(ux, uy) * head * 0.75f
    val base = end - Offset(ux, uy) * head * 0.25f
    val px = -uy; val py = ux
    val tri = Path().apply {
        moveTo(tip.x, tip.y)
        lineTo(base.x + px * head * 0.55f, base.y + py * head * 0.55f)
        lineTo(base.x - px * head * 0.55f, base.y - py * head * 0.55f)
        close()
    }
    drawPath(tri, ink)
}

/**
 * L / R shoulder plate (LR-1 visual refinement). One outline — a rounded rectangle whose side against the nearest
 * screen edge (the top in landscape) has small corners — and every layer is that outline: the soft shadow and the
 * seat are the same shape grown outwards, the bevel and the highlight are drawn clipped inside the cap. The cap
 * (body, bevel, highlight, letter) moves as one piece under a single transform when pressed, so no layer can slide
 * against another; the seat stays. With a key opacity below 100 % the whole key is drawn into one layer and faded
 * once, so overlapping layers never show through each other. Light from the upper left, as on the round keys.
 * Drawing only: position, size, touch area and the flat-side rule are unchanged.
 */
private fun DrawScope.drawShoulder(k: KeySlot, p: Float, a: Float, m: TextMeasurer, landscape: Boolean) {
    val pc = p.coerceIn(-0.25f, 1f)
    val down = pc.coerceAtLeast(0f)
    val up = (-pc).coerceAtLeast(0f) // release overshoot: a touch higher and brighter than at rest
    val rr = k.rect
    val h = rr.height
    val dp = density
    val rBottom = shoulderRadius(h, top = false, landscape = landscape)
    val rTop = shoulderRadius(h, top = true, landscape = landscape)
    fun outline(r: Rect, grow: Float) = Path().apply {
        addRoundRect(RoundRect(r.inflate(grow), CornerRadius(rTop + grow), CornerRadius(rTop + grow), CornerRadius(rBottom + grow), CornerRadius(rBottom + grow)))
    }
    val faded = a < 0.999f
    if (faded) drawContext.canvas.saveLayer(rr.inflate(10f * dp), Paint().apply { alpha = a })
    // 1. Soft contact shadow / ambient occlusion: the outline grown in small steps, each a little lighter and a
    //    little lower. Pulls in as the cap goes down. No rectangle, no hard edge, on any background.
    val lift = 1f - 0.65f * down + 0.4f * up
    for (i in 0 until 6) {
        val g = (1.2f + i * 0.9f) * dp
        drawPath(outline(rr.translate(0f, (0.6f + 0.25f * i) * dp * lift), g), Color.Black.copy(alpha = (0.085f - 0.012f * i) * lift.coerceAtMost(1f)))
    }
    // 2. Seat (the well the cap sits in): same outline grown by 2 dp, dark, with a faint lit lower lip.
    val seat = outline(rr, 2f * dp)
    drawPath(seat, Brush.verticalGradient(listOf(Color(0xFF080B0E), Color(0xFF12161B)), startY = rr.top - 2f * dp, endY = rr.bottom + 2f * dp))
    drawPath(seat, Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.White.copy(alpha = 0.07f), startY = rr.top - 2f * dp, endY = rr.bottom + 2f * dp), style = Stroke(1f * dp))
    // 3. Cap: one transform for all its parts.
    withTransform({
        translate(0f, (1.6f * down - 0.5f * up) * dp)
        scale(1f - 0.025f * down, 1f - 0.04f * down, pivot = rr.center)
    }) {
        val cap = outline(rr, 0f)
        drawPath(cap, Brush.verticalGradient(
            0f to pressedFace(Color(0xFF3A4048), pc), 0.45f to pressedFace(keyFace, pc), 1f to pressedFace(keyFaceDark, pc),
            startY = rr.top, endY = rr.bottom,
        ))
        // Bevel and highlight are bounded by the cap's own contour: drawn into a small layer, which is then masked by a
        // second layer holding only the cap shape, composited with DstIn (outside the cap that layer is empty, so
        // everything there goes). Only the convex cap outline and rectangles are drawn, so the GPU needs no stencil
        // buffer, unlike a path clip (LR-1 performance).
        val capBox = rr.inflate(2f * dp)
        drawContext.canvas.saveLayer(capBox, Paint())
        run {
            // Bevel: the cap's own edge, lit at the top and in shade at the bottom, continuous all round.
            drawPath(cap, Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.30f * (1f - 0.6f * down)), 0.30f to Color.White.copy(alpha = 0.06f * (1f - 0.6f * down)), 0.45f to Color.Transparent,
                0.65f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.45f),
                startY = rr.top, endY = rr.bottom,
            ), style = Stroke(2.4f * dp))
            // Highlight: a soft elliptical sheen in the upper part, bounded by the cap's own contour (no strip).
            val hl = 0.18f * (1f - 0.9f * down) + 0.05f * up
            if (hl > 0.005f) {
                val c = Offset(rr.center.x - rr.width * 0.05f, rr.top + h * 0.10f)
                val rx = rr.width * 0.66f
                withTransform({ scale(1f, (h * 0.55f) / rx, pivot = c) }) {
                    drawCircle(Brush.radialGradient(0f to Color.White.copy(alpha = hl), 0.5f to Color.White.copy(alpha = hl * 0.45f), 1f to Color.Transparent, center = c, radius = rx), radius = rx, center = c)
                }
            }
            drawContext.canvas.saveLayer(capBox, Paint().apply { blendMode = BlendMode.DstIn })
            drawPath(cap, Color.Black)
            drawContext.canvas.restore()
        }
        drawContext.canvas.restore()
        // Letter: same font and weight as before, centred on whole pixels, with a faint engraved shadow underneath.
        val style = TextStyle(fontSize = (h * 0.42f / dp / fontScale).sp, fontWeight = FontWeight.Medium)
        val t = m.measure(k.key!!.label, style.copy(color = pressedFace(keyText, pc * 0.6f)))
        val tl = Offset(kotlin.math.round(rr.center.x - t.size.width / 2f), kotlin.math.round(rr.center.y - t.size.height / 2f))
        drawText(m.measure(k.key.label, style.copy(color = Color.Black.copy(alpha = 0.45f))), topLeft = tl + Offset(0f, kotlin.math.round(0.8f * dp)))
        drawText(t, topLeft = tl)
    }
    if (faded) drawContext.canvas.restore()
}

/** SELECT / START capsule with a top highlight. */
internal fun DrawScope.drawPill(k: KeySlot, p: Float, a: Float, m: TextMeasurer, label: String = k.key!!.label, tint: Color? = null) {
    fun t(c: Color) = if (tint == null) c else Color(c.red * 0.78f + tint.red * 0.22f * 0.55f, c.green * 0.78f + tint.green * 0.22f * 0.55f, c.blue * 0.78f + tint.blue * 0.22f * 0.85f + 0.035f, c.alpha)
    val pc = p.coerceIn(-0.25f, 1f)
    val rr = k.rect
    drawRoundRect(Color(0xFF0B0F13).copy(alpha = a), topLeft = rr.topLeft - Offset(2.5f * density, 2.5f * density), size = Size(rr.width + 5f * density, rr.height + 5f * density), cornerRadius = CornerRadius(rr.height))
    val inset = 1.8f * density * pc
    val face = Rect(rr.left + inset, rr.top + inset, rr.right - inset, rr.bottom - inset * 0.3f)
    drawRoundRect(Brush.verticalGradient(listOf(pressedFace(t(Color(0xFF353B42)), pc), pressedFace(t(keyFace), pc), pressedFace(t(keyFaceDark), pc)), startY = face.top, endY = face.bottom), topLeft = face.topLeft, size = face.size, cornerRadius = CornerRadius(face.height / 2f), alpha = a)
    val hl = 0.5f * (1f - 0.95f * pc.coerceAtLeast(0f))
    drawRoundRect(Color.White.copy(alpha = hl * 0.3f * a), topLeft = Offset(face.left + face.height * 0.4f, face.top + face.height * 0.1f), size = Size(face.width - face.height * 0.8f, face.height * 0.22f), cornerRadius = CornerRadius(face.height * 0.11f))
    val wide = label.length > 2 && label.any { it.code > 0x2E80 } // CJK labels of the ⇅ key
    val t = m.measure(label, TextStyle(color = pressedFace(keyText, pc * 0.6f).copy(alpha = a), fontSize = (face.height * (if (wide) 0.40f else 0.46f) / density / fontScale).sp, fontWeight = FontWeight.Medium, letterSpacing = 0.04.em))
    drawText(t, topLeft = face.center - Offset(t.size.width / 2f, t.size.height / 2f))
}

/** GooseyArc disc D-pad (INPUT_SPEC §4.1 #7): sunken well, disc with radial grain and 8 ticks, V arrows, centre dimple. */
private fun DrawScope.drawDpad(k: KeySlot, motion: PadMotion?, platform: Platform, a: Float) {
    val c = k.center
    val r = k.size.width / 2f
    val tilt = motion?.tilt?.value ?: Offset.Zero
    val dirs = motion?.dpadDirs ?: 0
    // Sunken well.
    drawCircle(Color(0xFF1C222A).copy(alpha = a), radius = r * 1.07f, center = c)
    drawCircle(grooveDark.copy(alpha = a), radius = r * 0.995f, center = c)
    val disc = r * 0.9f
    val off = Offset(tilt.x * r * DPAD_SHIFT, tilt.y * r * DPAD_SHIFT)
    // Shadow moves the opposite way of the tilt.
    drawCircle(Color.Black.copy(alpha = 0.5f * a), radius = disc, center = c - off * 0.6f + Offset(0f, r * 0.03f))
    val mag = hypot(tilt.x, tilt.y)
    val ang = Math.toDegrees(atan2(tilt.y.toDouble(), tilt.x.toDouble())).toFloat()
    val cc = c + off
    rotate(ang, pivot = cc) {
        // Squash along the tilt direction (simulated lean).
        scale(1f - 0.06f * mag, 1f, pivot = cc) {
            rotate(-ang, pivot = cc) {
                drawCircle(Brush.radialGradient(listOf(Color(0xFF393F47), Color(0xFF2A3037), Color(0xFF1D2228)), center = cc - Offset(disc * 0.25f, disc * 0.3f), radius = disc * 1.4f), radius = disc, center = cc, alpha = a)
                // Fine radial grain.
                for (i in 0 until 72) {
                    val t = Math.toRadians(i * 5.0)
                    val dx = kotlin.math.cos(t).toFloat(); val dy = kotlin.math.sin(t).toFloat()
                    drawLine(Color.White.copy(alpha = 0.025f * a), cc + Offset(dx, dy) * disc * 0.35f, cc + Offset(dx, dy) * disc * 0.97f, strokeWidth = 1f)
                }
                // Eight ticks: four solid (cardinal), four faint (diagonal).
                for (i in 0 until 8) {
                    val t = Math.toRadians(i * 45.0)
                    val dx = kotlin.math.cos(t).toFloat(); val dy = kotlin.math.sin(t).toFloat()
                    val col = if (i % 2 == 0) Color(0xFF5A616A) else Color(0xFF3A4047)
                    drawLine(col.copy(alpha = a), cc + Offset(dx, dy) * disc * 0.86f, cc + Offset(dx, dy) * disc * 0.97f, strokeWidth = 1.6f * density)
                }
                // V arrows, the pressed direction in platform colour.
                val hot = GaColors.platformAccent(platform)
                fun arrow(dx: Float, dy: Float, on: Boolean) {
                    val tip = cc + Offset(dx, dy) * disc * 0.58f
                    val back = cc + Offset(dx, dy) * disc * 0.44f
                    val perp = Offset(-dy, dx) * disc * 0.16f
                    val path = Path().apply { moveTo(back.x + perp.x, back.y + perp.y); lineTo(tip.x, tip.y); lineTo(back.x - perp.x, back.y - perp.y) }
                    drawPath(path, (if (on) hot else arrowIdle).copy(alpha = a), style = Stroke(width = disc * 0.075f, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                }
                arrow(0f, -1f, dirs and Buttons.UP != 0)
                arrow(0f, 1f, dirs and Buttons.DOWN != 0)
                arrow(-1f, 0f, dirs and Buttons.LEFT != 0)
                arrow(1f, 0f, dirs and Buttons.RIGHT != 0)
                // Thumb dimple.
                drawCircle(Brush.radialGradient(listOf(Color(0xFF111519), Color(0xFF262C33)), center = cc, radius = disc * 0.2f), radius = disc * 0.2f, center = cc, alpha = a)
            }
        }
    }
}

/**
 * Classic cross pad (batch 5 preset D, original drawing): a plus-shaped key in the same sunken round well as
 * the disc. Same press feedback as the disc — it leans toward the pressed direction (shift + shadow the other
 * way), the pressed arm darkens and its arrow lights in the platform colour.
 */
private fun DrawScope.drawDpadCross(k: KeySlot, motion: PadMotion?, platform: Platform, a: Float) {
    val c = k.center
    val r = k.size.width / 2f
    val tilt = motion?.tilt?.value ?: Offset.Zero
    val dirs = motion?.dpadDirs ?: 0
    drawCircle(Color(0xFF1C222A).copy(alpha = a), radius = r * 1.02f, center = c)
    drawCircle(grooveDark.copy(alpha = a), radius = r * 0.95f, center = c)
    val arm = r * 0.80f
    val aw = r * 0.58f
    val off = Offset(tilt.x * r * DPAD_SHIFT * 0.7f, tilt.y * r * DPAD_SHIFT * 0.7f)
    val cc = c + off
    val corner = CornerRadius(aw * 0.16f)
    // Shadow, then the two bars of the cross.
    drawRoundRect(Color.Black.copy(alpha = 0.5f * a), Offset(c.x - arm - off.x * 0.6f, c.y - aw / 2f - off.y * 0.6f + r * 0.04f), Size(arm * 2, aw), corner)
    drawRoundRect(Color.Black.copy(alpha = 0.5f * a), Offset(c.x - aw / 2f - off.x * 0.6f, c.y - arm - off.y * 0.6f + r * 0.04f), Size(aw, arm * 2), corner)
    val body = Brush.linearGradient(listOf(Color(0xFF424953), Color(0xFF2B3138), Color(0xFF1E2329)), cc - Offset(arm, arm), cc + Offset(arm, arm))
    drawRoundRect(body, Offset(cc.x - arm, cc.y - aw / 2f), Size(arm * 2, aw), corner, alpha = a)
    drawRoundRect(body, Offset(cc.x - aw / 2f, cc.y - arm), Size(aw, arm * 2), corner, alpha = a)
    drawRoundRect(Color.White.copy(alpha = 0.06f * a), Offset(cc.x - arm, cc.y - aw / 2f), Size(arm * 2, aw), corner, style = Stroke(1f * density))
    drawRoundRect(Color.White.copy(alpha = 0.06f * a), Offset(cc.x - aw / 2f, cc.y - arm), Size(aw, arm * 2), corner, style = Stroke(1f * density))
    val hot = GaColors.platformAccent(platform)
    fun armDir(dx: Float, dy: Float, on: Boolean) {
        if (on) {
            // The pressed arm sinks a little: darker face.
            val tl = if (dx != 0f) Offset(if (dx > 0) cc.x + aw / 2f else cc.x - arm, cc.y - aw / 2f) else Offset(cc.x - aw / 2f, if (dy > 0) cc.y + aw / 2f else cc.y - arm)
            val sz = if (dx != 0f) Size(arm - aw / 2f, aw) else Size(aw, arm - aw / 2f)
            drawRoundRect(Color.Black.copy(alpha = 0.22f * a), tl, sz, corner)
        }
        val tip = cc + Offset(dx, dy) * arm * 0.82f
        val back = cc + Offset(dx, dy) * arm * 0.58f
        val perp = Offset(-dy, dx) * aw * 0.22f
        val path = Path().apply { moveTo(tip.x, tip.y); lineTo(back.x + perp.x, back.y + perp.y); lineTo(back.x - perp.x, back.y - perp.y); close() }
        drawPath(path, (if (on) hot else arrowIdle).copy(alpha = a * if (on) 1f else 0.7f))
    }
    armDir(0f, -1f, dirs and Buttons.UP != 0)
    armDir(0f, 1f, dirs and Buttons.DOWN != 0)
    armDir(-1f, 0f, dirs and Buttons.LEFT != 0)
    armDir(1f, 0f, dirs and Buttons.RIGHT != 0)
    // Shallow centre dimple.
    drawCircle(Brush.radialGradient(listOf(Color(0xFF161A1F), Color(0xFF2A3037)), center = cc, radius = aw * 0.32f), radius = aw * 0.32f, center = cc, alpha = a)
}

/**
 * Fast-forward dial — restored to the 1.6-rc5 look (batch 3.1, owner: the original is the only visual
 * reference). Measured at 4× on S04-01 (dark screen), S04-07 (white screen) and S04-08 (8×):
 * - the whole dial follows the key opacity (85 % by default);
 * - rail: near-black, 129 dp × 10 dp with round ends, a faint lighter lower rim, centred 3 dp below the
 *   slot centre;
 * - numbers 1 2 3 5 8: ~11.5 sp bold, grey with a dark outline, 26 dp apart, centre 12 dp above the
 *   rail; the current one in platform colour;
 * - a small grey dot under every stop (the knob covers the current one);
 * - knob: 15.7 × 22.9 dp rounded capsule, semi-transparent grey body (the picture shows through),
 *   near-opaque grey rim, six dark vertical ridges, soft drop shadow, a platform-colour bar on its
 *   top edge joined to the current number by a short stem, a tiny platform-colour notch at the bottom.
 * Drag behaviour (A-16) is unchanged: the knob follows the finger, snaps through the stops and settles
 * on the nearest one when released.
 */
private fun DrawScope.drawFfDial(k: KeySlot, motion: PadMotion?, m: TextMeasurer, platform: Platform, a: Float) {
    if (k.vertical) {
        // Upright dial (editor phase 3): the original dial turned a quarter (1× bottom, 8× top); its numbers stay upright.
        val flat = k.copy(size = Size(k.size.height, k.size.width), vertical = false)
        rotate(-90f, pivot = k.center) { drawFfDialFlat(flat, motion, m, platform, a, uprightNumbers = true) }
    } else drawFfDialFlat(k, motion, m, platform, a, uprightNumbers = false)
}

private fun DrawScope.drawFfDialFlat(k: KeySlot, motion: PadMotion?, m: TextMeasurer, platform: Platform, a: Float, uprightNumbers: Boolean) {
    val u = k.size.height / 40f // 1 dp at the key's scale
    val cy = k.center.y + 3f * u
    val (l, r) = ffTrack(k)
    val hot = GaColors.platformAccent(platform)
    val idx = motion?.ffIndex ?: 0
    // Rail: a near-black recess (darker at the top) with a faint light lip along its lower edge.
    // Colours are the 1.6-rc5 close-up values divided by the default key opacity (0.85), so the dial
    // drawn at that opacity reproduces the reference pixels (DESIGN_TOKENS §7.4).
    val railH = 10f * u
    val railL = l - 12.5f * u
    val railR = r + 12.5f * u
    val railTop = cy - railH / 2f
    drawRoundRect(Color(0xFF202122).copy(alpha = a), topLeft = Offset(railL, railTop + 1f * u), size = Size(railR - railL, railH), cornerRadius = CornerRadius(railH / 2f))
    drawRoundRect(
        Brush.verticalGradient(listOf(Color(0xFF010204), Color(0xFF070A0F)), startY = railTop, endY = railTop + railH),
        topLeft = Offset(railL, railTop), size = Size(railR - railL, railH), cornerRadius = CornerRadius(railH / 2f), alpha = a,
    )
    // Stop dots.
    FF_STOPS.indices.forEach { i ->
        val x = l + (r - l) * i / (FF_STOPS.size - 1)
        drawCircle(Color(0xFF5A616B).copy(alpha = a), radius = 1.3f * u, center = Offset(x, cy + 10.3f * u))
    }
    // Knob: dark pill (lighter cap band), five light ridges, grey rim, platform bar + translucent stem
    // to the current number, a faint platform-colour notch at the bottom.
    val kx = ffKnobX(k, motion)
    val kw = 16f * u
    val kh = 22.9f * u
    val top = cy - kh / 2f
    val radius = CornerRadius(6.5f * u)
    val kl = kx - kw / 2f
    drawRoundRect(Color.Black.copy(alpha = 0.35f * a), topLeft = Offset(kl, top + 0.8f * u), size = Size(kw, kh), cornerRadius = radius)
    drawRoundRect(
        Brush.verticalGradient(
            0f to Color(0xFF3D4550), 0.2f to Color(0xFF31373E), 0.3f to Color(0xFF1D2228), 1f to Color(0xFF1D2228),
            startY = top, endY = top + kh,
        ),
        topLeft = Offset(kl, top), size = Size(kw, kh), cornerRadius = radius, alpha = a,
    )
    val ridge = Brush.verticalGradient(listOf(Color(0xFF585D63), Color(0xFF4C5258)), startY = top + 5.3f * u, endY = top + 17.2f * u)
    for (i in -2..2) {
        val x = kx + i * 2.57f * u
        drawLine(ridge, Offset(x, top + 5.3f * u), Offset(x, top + 17.2f * u), strokeWidth = 1.0f * u, alpha = a)
    }
    drawLine(hot.copy(alpha = 0.6f * a), Offset(kx, top + 2f * u), Offset(kx, cy - 8.6f * u), strokeWidth = 1.0f * u)
    drawRoundRect(Color(0xFF7D8895).copy(alpha = a), topLeft = Offset(kl + 0.45f * u, top + 0.45f * u), size = Size(kw - 0.9f * u, kh - 0.9f * u), cornerRadius = CornerRadius(6.05f * u), style = Stroke(0.9f * u))
    drawRoundRect(hot.copy(alpha = a), topLeft = Offset(kx - 2.85f * u, top + 1.9f * u), size = Size(5.7f * u, 1.3f * u), cornerRadius = CornerRadius(0.5f * u))
    drawRoundRect(hot.copy(alpha = 0.22f * a), topLeft = Offset(kx - 1f * u, top + kh - 2.1f * u), size = Size(2f * u, 0.8f * u), cornerRadius = CornerRadius(0.4f * u))
    // Numbers: grey with a small dark offset shadow (lower right); the current one in platform colour.
    // D-133 UI-D23: drawn after the knob (the knob no longer hides the current number), 2 dp higher, never below 10 sp
    // (the portrait NDS dial at scale 0.68 drew them at about 7.8 sp).
    FF_STOPS.forEachIndexed { i, v ->
        val x = l + (r - l) * i / (FF_STOPS.size - 1)
        val base = TextStyle(fontSize = (maxOf(11.5f * u, 10f * density) / density / fontScale).sp, fontWeight = FontWeight.Bold)
        val fill = m.measure(v.toString(), base.copy(color = (if (i == idx) hot else Color(0xFF56606D)).copy(alpha = a)))
        val tl = Offset(x - fill.size.width / 2f, cy - 14.2f * u - fill.size.height / 2f)
        val nc = Offset(x, cy - 14.2f * u)
        rotate(if (uprightNumbers) 90f else 0f, pivot = nc) {
            if (i != idx) drawText(m.measure(v.toString(), base.copy(color = Color(0xFF363A3F).copy(alpha = a))), topLeft = tl + Offset(0.55f * u, 0.6f * u))
            drawText(fill, topLeft = tl)
        }
    }
}

private fun shade(c: Color, k: Float) = Color(c.red * k, c.green * k, c.blue * k, c.alpha)
private fun lighten(c: Color, k: Float) = Color(c.red + (1 - c.red) * k, c.green + (1 - c.green) * k, c.blue + (1 - c.blue) * k, c.alpha)

/** Haptics through the vibrator directly (INPUT_SPEC §7), level 1–10. */
/** Device-test probe (P6): vibrations asked for and the last level. */
object VibeStats { @Volatile @JvmField var buzzes = 0; @Volatile @JvmField var lastLevel = 0 }

class PadVibrator(private val feedback: xyz.goosegba.arc.core.designsystem.Feedback) {
    fun buzz(level: Int, cartridge: Boolean = false) {
        if (!feedback.pulse(level, cartridge)) return
        VibeStats.buzzes++; VibeStats.lastLevel = level
    }
}

internal fun vibrator(ctx: Context): PadVibrator? =
    xyz.goosegba.arc.core.designsystem.Feedback.of(ctx)?.let { PadVibrator(it) }

/**
 * Measures [text]; when it is wider than [maxWidth] (long player names on added keys, owner 2026-12-02) the font is
 * scaled down until it fits, so the text never leaves the key.
 */
fun fitText(m: TextMeasurer, text: String, style: TextStyle, maxWidth: Float): androidx.compose.ui.text.TextLayoutResult {
    var lay = m.measure(text, style.copy(), softWrap = false, maxLines = 1)
    var st = style
    repeat(3) {
        if (lay.size.width <= maxWidth || maxWidth <= 0f) return lay
        st = st.copy(fontSize = st.fontSize * (maxWidth / lay.size.width) * 0.97f)
        lay = m.measure(text, st, softWrap = false, maxLines = 1)
    }
    return lay
}

/**
 * LR-1 performance (owner order 《LR-1性能验收及按键透明度补充确认》 §五): the shoulder is a dozen drawing operations with
 * a clip, and the pad is replayed on every game frame, so without a cache those operations are sent to the GPU 60 times
 * a second although the key rarely changes. Each shoulder of the game pad is recorded once into its own small offscreen
 * layer (the key plus the 10 dp its shadow may reach) placed on whole pixels, and redrawn only when its size, place,
 * press depth or orientation changes; between changes a frame only composites that layer. The key opacity is the
 * layer's own alpha — the whole key fades once, exactly like the former save-layer, without recording it again.
 * The drawing itself is [drawShoulder] unchanged (called at full opacity into the layer). Two layers per pad, created
 * once and reused, released with the pad.
 */
class ShoulderLayers(private val graphics: GraphicsContext) {
    private class Entry(val layer: GraphicsLayer) { var key: Any? = null }
    private val entries = HashMap<String, Entry>()
    fun draw(scope: DrawScope, k: KeySlot, p: Float, a: Float, m: TextMeasurer, landscape: Boolean) = with(scope) {
        val r = k.rect.inflate(10f * density)
        val x0 = kotlin.math.floor(r.left).toInt(); val y0 = kotlin.math.floor(r.top).toInt()
        val size = IntSize(kotlin.math.ceil(r.right).toInt() - x0, kotlin.math.ceil(r.bottom).toInt() - y0)
        if (size.width <= 0 || size.height <= 0) return@with
        val e = entries.getOrPut(k.id) { Entry(graphics.createGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }) }
        val key = ShoulderKey(k.key, k.size.width, k.size.height, k.center.x, k.center.y, size, p, landscape, density)
        if (e.key != key) {
            // drawn in screen coordinates moved by whole pixels only, so every rounding inside is the same as on screen
            val at = k.copy(alpha = 1f)
            e.layer.record(this, layoutDirection, size) { translate(-x0.toFloat(), -y0.toFloat()) { drawShoulder(at, p, 1f, m, landscape) } }
            e.key = key
        }
        e.layer.topLeft = IntOffset(x0, y0)
        e.layer.alpha = a.coerceIn(0f, 1f)
        drawLayer(e.layer)
    }

    fun release() { for (e in entries.values) graphics.releaseGraphicsLayer(e.layer); entries.clear() }

    private data class ShoulderKey(val key: PadKey?, val w: Float, val h: Float, val cx: Float, val cy: Float, val size: IntSize, val p: Float, val landscape: Boolean, val density: Float)
}
