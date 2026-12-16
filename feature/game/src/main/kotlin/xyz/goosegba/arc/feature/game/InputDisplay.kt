// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import xyz.goosegba.arc.engine.api.Buttons

/**
 * X-INPUT-03 live input display (E3-H). Pure Kotlin: the configuration (per layout family and orientation, stored in
 * the portable settings like the quick menu) and the model of one moment of input, with every source kept apart:
 *
 *  - the physical input: on-screen keys under a finger, locked keys (E3-G) and controller keys / sticks as the device
 *    reports them;
 *  - the mapped input: the game buttons each of them stands for (a combination several, a turbo key pulsing);
 *  - the final input: the buttons the core really receives on this frame (read from the runtime).
 *
 * The display only reads; it never changes the input and never takes a touch.
 */
data class InputDisplayConfig(
    val enabled: Boolean = false,
    /** Top-left corner of the panel as fractions of the usable screen (clamped so the panel stays fully visible). */
    val x: Float = 0.02f,
    val y: Float = 0.03f,
    /** Size factor of the panel. */
    val scale: Float = 1f,
    /** Opacity of the panel, 0.3 … 1. */
    val alpha: Float = 0.85f,
    /** Show the source rows (touch / controller) above the core row; off = only the final core input. */
    val sources: Boolean = true,
) {
    fun toJson(): String = "{\"v\":1,\"on\":$enabled,\"x\":$x,\"y\":$y,\"scale\":$scale,\"alpha\":$alpha,\"sources\":$sources}"

    companion object {
        val SCALES = 0.7f..1.6f
        val ALPHAS = 0.3f..1f

        /** Portable settings key (Settings/settings.json: sync, full backup and moving devices keep it). */
        fun key(family: LayoutFamily, landscape: Boolean) = "inputDisplay.${family.name}.${if (landscape) "land" else "port"}"

        /** Never fails: anything missing, unknown or out of range falls back to the default. */
        fun fromJson(s: String?): InputDisplayConfig {
            if (s.isNullOrBlank()) return InputDisplayConfig()
            val d = InputDisplayConfig()
            fun b(k: String, def: Boolean) = Regex(""""$k"\s*:\s*(true|false)""").find(s)?.groupValues?.get(1)?.toBoolean() ?: def
            fun f(k: String, def: Float, r: ClosedFloatingPointRange<Float>) =
                Regex(""""$k"\s*:\s*(-?[0-9.eE+-]+)""").find(s)?.groupValues?.get(1)?.toFloatOrNull()?.takeUnless { it.isNaN() }?.coerceIn(r) ?: def
            return InputDisplayConfig(
                enabled = b("on", d.enabled),
                x = f("x", d.x, 0f..1f), y = f("y", d.y, 0f..1f),
                scale = f("scale", d.scale, SCALES), alpha = f("alpha", d.alpha, ALPHAS),
                sources = b("sources", d.sources),
            )
        }
    }
}

/** What one on-screen key contributes. */
enum class TouchKind { KEY, DIRECTION, COMBO, TURBO }

/**
 * One physical touch source: [label] as on the key, [bits] the game buttons it maps to, [locked] held by E3-G instead
 * of a finger ([finger] and [locked] can both be true while a finger rests on a locked key).
 */
data class TouchEntry(val id: String, val label: String, val kind: TouchKind, val bits: Int, val finger: Boolean, val locked: Boolean)

/** One physical controller source: [raw] as the device reports it (key name, stick / hat direction), [bits] its game buttons. */
data class PadEntry(val device: Int, val raw: String, val bits: Int)

/** One moment of input. [core] = the buttons the core receives now; [turboOn] = the turbo pulse is in its "on" phase. */
/**
 * [motion] = the core buttons of the tilt directions (X-MOTION-05), null when the tilt mode is off. They reach the core
 * only while no touch or controller direction is held ([GameRuntime.withMotion]); the glass ball's position is never shown
 * as input.
 */
data class InputSnapshot(val touch: List<TouchEntry> = emptyList(), val pad: List<PadEntry> = emptyList(), val core: Int = 0, val turboOn: Boolean = false, val motion: Int? = null) {
    /** Buttons the touch sources map to (turbo counted whole: its pulse shows in [core]). */
    val touchBits: Int get() = touch.fold(0) { a, e -> a or e.bits }
    val padBits: Int get() = pad.fold(0) { a, e -> a or e.bits }
    /** Mapped buttons of every source together (before the turbo pulse and the pause gate). */
    val mappedBits: Int get() = touchBits or padBits
}

/** Touch sources of the pad from its slots, the fingers on it, the finger's D-pad directions and the E3-G locks. */
fun touchEntries(slots: List<KeySlotRef>, fingers: Set<String>, fingerDirs: Int, locks: Set<String>): List<TouchEntry> {
    val out = ArrayList<TouchEntry>()
    for ((id, bit) in KeyLocks.DIRS) {
        val f = fingerDirs and bit != 0
        val l = id in locks
        if (f || l) out += TouchEntry(id, lockLabel(id, slots), TouchKind.DIRECTION, bit, f, l)
    }
    for (s in slots) {
        if (s.key == PadKey.DPAD) continue
        val f = s.id in fingers
        val l = s.id in locks
        if (!f && !l) continue
        val bits = s.key?.bits ?: s.custom?.bits ?: 0
        if (bits == 0) continue // function keys (menu, rewind, fast-forward, ⇅) are not game input
        val kind = when (s.custom?.kind) { CustomKind.COMBO -> TouchKind.COMBO; CustomKind.TURBO -> TouchKind.TURBO; else -> TouchKind.KEY }
        out += TouchEntry(s.id, s.custom?.shown ?: s.key!!.label, kind, bits, f, l)
    }
    return out
}

/** Buttons of the core row for a family, in display order (directions are drawn as a cross). */
fun coreButtons(family: LayoutFamily): List<Pair<String, Int>> = when (family) {
    LayoutFamily.GB, LayoutFamily.FC -> listOf("B" to Buttons.B, "A" to Buttons.A, "SELECT" to Buttons.SELECT, "START" to Buttons.START)
    LayoutFamily.GBA -> listOf("L" to Buttons.L, "R" to Buttons.R, "B" to Buttons.B, "A" to Buttons.A, "SELECT" to Buttons.SELECT, "START" to Buttons.START)
    LayoutFamily.NDS -> listOf("L" to Buttons.L, "R" to Buttons.R, "Y" to Buttons.Y, "X" to Buttons.X, "B" to Buttons.B, "A" to Buttons.A, "SELECT" to Buttons.SELECT, "START" to Buttons.START)
}

/** Short names of game buttons ("A+B", "→"), for the mapped part of a source. */
fun buttonNames(bits: Int): String {
    val names = listOf(Buttons.UP to "↑", Buttons.DOWN to "↓", Buttons.LEFT to "←", Buttons.RIGHT to "→", Buttons.A to "A", Buttons.B to "B",
        Buttons.X to "X", Buttons.Y to "Y", Buttons.L to "L", Buttons.R to "R", Buttons.SELECT to "SELECT", Buttons.START to "START")
    return names.filter { bits and it.first != 0 }.joinToString("+") { it.second }
}

/**
 * D-133 UI-D12: the name a controller key is shown under ("BUTTON_L1" → "L1", "BUTTON_START" → "Start", "DPAD_UP" → "↑"):
 * the key's printed name, never the Android key-code constant. Unknown keys: words of the constant, capitalised.
 */
fun padKeyLabel(raw: String): String {
    val r = raw.removePrefix("KEYCODE_")
    PAD_KEY_LABELS[r]?.let { return it }
    if (!r.matches(Regex("[A-Z0-9_]+"))) return r // stick / hat text built by the game screen
    return r.removePrefix("BUTTON_").split('_').filter { it.isNotEmpty() }.joinToString(" ") { w -> if (w.length <= 2) w else w[0] + w.substring(1).lowercase() }
}

private val PAD_KEY_LABELS = mapOf(
    "BUTTON_A" to "A", "BUTTON_B" to "B", "BUTTON_X" to "X", "BUTTON_Y" to "Y", "BUTTON_C" to "C", "BUTTON_Z" to "Z",
    "BUTTON_L1" to "L1", "BUTTON_R1" to "R1", "BUTTON_L2" to "L2", "BUTTON_R2" to "R2", "BUTTON_THUMBL" to "L3", "BUTTON_THUMBR" to "R3",
    "BUTTON_START" to "Start", "BUTTON_SELECT" to "Select", "BUTTON_MODE" to "Mode",
    "DPAD_UP" to "↑", "DPAD_DOWN" to "↓", "DPAD_LEFT" to "←", "DPAD_RIGHT" to "→", "DPAD_CENTER" to "OK",
    "ENTER" to "Enter", "DEL" to "Backspace", "SPACE" to "Space", "ESCAPE" to "Esc",
)

/** Device name of a controller key code ("KEYCODE_BUTTON_A" → "BUTTON_A"); a stick or hat direction keeps its own text. */
fun rawKeyName(keyCodeString: String): String = keyCodeString.removePrefix("KEYCODE_")

/** A rectangle in px (left, top, right, bottom) the panel must not cover (a status bar or prompt shown now). */
data class AvoidArea(val l: Float, val t: Float, val r: Float, val b: Float) {
    fun hits(x: Float, y: Float, w: Float, h: Float) = x < r && x + w > l && y < b && y + h > t
}

/**
 * Top-left of a [pw] x [ph] panel inside a [w] x [h] area, in px: the saved position, clamped so the panel stays fully
 * visible, then moved only as far as needed (below, else above) so it covers none of [avoid]. The saved [cfg] is never
 * changed: once the bar or prompt is gone the panel is back where the player put it.
 */
fun placePanel(cfg: InputDisplayConfig, w: Float, h: Float, pw: Float, ph: Float, avoid: List<AvoidArea> = emptyList(), gap: Float = 0f): Pair<Float, Float> {
    val x = (cfg.x * w).coerceIn(0f, maxOf(0f, w - pw))
    var y = (cfg.y * h).coerceIn(0f, maxOf(0f, h - ph))
    repeat(avoid.size) {
        val a = avoid.firstOrNull { it.hits(x, y, pw, ph) } ?: return x to y
        val below = a.b + gap
        val above = a.t - gap - ph
        y = when {
            below + ph <= h && avoid.none { o -> o !== a && o.hits(x, below, pw, ph) } -> below
            above >= 0f -> above
            below + ph <= h -> below
            else -> return x to y // no room either side: stay (the prompt is drawn above the panel)
        }
    }
    return x to y
}
