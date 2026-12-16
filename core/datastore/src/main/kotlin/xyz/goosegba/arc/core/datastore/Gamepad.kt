// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.datastore

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.max

/*
 * External controllers and keyboards (INPUT_SPEC §6, F-PAD-01 / F-PAD-02), batch 6. New code.
 * The game screen installs a handler in [GamepadHub]; MainActivity forwards key and joystick events to it.
 * While no handler is installed (library, settings, menus open) events take the normal Android path, so a
 * controller can move focus through menus.
 */

/** Bindable functions, in the order of F-PAD-02 (first 15); X / Y are NDS defaults only (F-PAD-01). */
enum class PadFunction(val game: Boolean) {
    UP(true), DOWN(true), LEFT(true), RIGHT(true), A(true), B(true), L(true), R(true), START(true), SELECT(true),
    QUICK_SAVE(false), QUICK_LOAD(false), HOLD_FAST(false), TOGGLE_FAST(false), MENU(false),
    X(true), Y(true),
    /** Reset Game (D-103): bindable, never bound by default; same anti-mis-touch check and confirmation as every entry. */
    RESET(false),
    HOLD_SLOW(false), TOGGLE_SLOW(false), NORMAL_SPEED(false), STEP_FRAME(false);

    companion object {
        val bindable = entries.take(15) + RESET + X + Y + HOLD_SLOW + TOGGLE_SLOW + NORMAL_SPEED + STEP_FRAME
    }
}

object GamepadMapping {
    /** INPUT_SPEC §6.1. Keyboard letters are the keys Z / X / A / S, Enter and Backspace (DEL). */
    fun default(keyCode: Int, nds: Boolean): PadFunction? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> PadFunction.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> PadFunction.DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> PadFunction.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> PadFunction.RIGHT
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_X -> PadFunction.A
        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_Z -> PadFunction.B
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_A -> PadFunction.L
        KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_S -> PadFunction.R
        KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_ENTER -> PadFunction.START
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_DEL -> PadFunction.SELECT
        KeyEvent.KEYCODE_BUTTON_X -> if (nds) PadFunction.X else null
        KeyEvent.KEYCODE_BUTTON_Y -> if (nds) PadFunction.Y else null
        else -> null
    }

    /** Custom bindings win over the defaults (INPUT_SPEC §6.2). */
    fun resolve(keyCode: Int, custom: Map<Int, PadFunction>, nds: Boolean): PadFunction? {
        val f = custom[keyCode] ?: return default(keyCode, nds)
        if (!nds && (f == PadFunction.X || f == PadFunction.Y)) return default(keyCode, false)
        return f
    }

    /** Exchange the two physical face buttons only. Never replace an unrelated custom shortcut. */
    fun swapFaces(custom: Map<Int, PadFunction>, xy: Boolean): Map<Int, PadFunction>? {
        val a = if (xy) KeyEvent.KEYCODE_BUTTON_X else KeyEvent.KEYCODE_BUTTON_A
        val b = if (xy) KeyEvent.KEYCODE_BUTTON_Y else KeyEvent.KEYCODE_BUTTON_B
        val fa = default(a, true)!!
        val fb = default(b, true)!!
        if (custom.any { (key, value) -> (key == a || key == b) != (value == fa || value == fb) }) return null
        val rest = custom - a - b
        return if (custom[a] == fb && custom[b] == fa) rest else rest + (a to fb) + (b to fa)
    }

    fun encode(m: Map<Int, PadFunction>): String = m.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${it.value.name}" }
    fun decode(s: String?): Map<Int, PadFunction> = s.orEmpty().split(';').mapNotNull { e ->
        val (k, v) = e.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
        val code = k.toIntOrNull() ?: return@mapNotNull null
        val f = PadFunction.entries.firstOrNull { it.name == v && it in PadFunction.bindable } ?: return@mapNotNull null
        code to f
    }.toMap()

    /** Stick threshold: the larger of the device's dead zone and 0.32 (INPUT_SPEC §6.1). */
    fun threshold(flat: Float) = max(flat, 0.32f)

    /**
     * E6-C: the player's left-stick calibration (toolbox › 摇杆校准), kept current by MainActivity from the settings.
     * The default gives exactly the old rule (StickCalibrationTest).
     */
    @Volatile var calibration: xyz.goosegba.arc.core.model.StickCalibration = xyz.goosegba.arc.core.model.StickCalibration()

    /** Directions from the left stick (calibrated) and the hat axes. */
    fun axisDirections(x: Float, y: Float, hatX: Float, hatY: Float, flat: Float): Set<PadFunction> {
        val s = calibration.directions(x, y, flat)
        val out = HashSet<PadFunction>()
        if (s[0] || hatX < -0.5f) out += PadFunction.LEFT
        if (s[1] || hatX > 0.5f) out += PadFunction.RIGHT
        if (s[2] || hatY < -0.5f) out += PadFunction.UP
        if (s[3] || hatY > 0.5f) out += PadFunction.DOWN
        return out
    }

    /** True for events from a real input device (not the on-screen keyboard / injected virtual keyboard). */
    fun fromRealDevice(e: KeyEvent): Boolean = e.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD && InputDevice.getDevice(e.deviceId)?.isVirtual != true

    fun isControllerSource(source: Int): Boolean =
        source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
            source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
            source and InputDevice.SOURCE_DPAD == InputDevice.SOURCE_DPAD ||
            source and InputDevice.SOURCE_KEYBOARD == InputDevice.SOURCE_KEYBOARD

    fun keyName(code: Int): String = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
}

/**
 * Pressed state per device, merged (INPUT_SPEC §6.3): several controllers at once; a removed or changed
 * device releases all of its keys at once.
 */
class GamepadState(private val fcPorts: Boolean = false) {
    private val keys = HashMap<Int, MutableMap<Int, PadFunction>>()
    private val axes = HashMap<Int, Set<PadFunction>>()
    private val ports = arrayOfNulls<Int>(2)

    /** Claim a port only on real game input. A pause releases keys but must not swap players. */
    private fun claim(device: Int) {
        if (!fcPorts || device in ports) return
        val free = ports.indexOf(null)
        if (free >= 0) ports[free] = device
    }

    fun key(device: Int, f: PadFunction, down: Boolean, code: Int = f.ordinal) {
        // Two physical keys on one device can both map to A. Release only the key that went up.
        if (down && f.game && f != PadFunction.L && f != PadFunction.R && f != PadFunction.X && f != PadFunction.Y) claim(device)
        if (down) keys.getOrPut(device) { HashMap() }[code] = f
        else keys[device]?.remove(code)
    }
    fun axes(device: Int, dirs: Set<PadFunction>) {
        if (dirs.isNotEmpty()) claim(device)
        axes[device] = dirs
    }
    fun release(device: Int, keepPort: Boolean = false) {
        keys.remove(device); axes.remove(device)
        // A capability refresh invalidates held input, not the FC player's assignment.
        if (keepPort) return
        val i = ports.indexOf(device)
        if (i >= 0) ports[i] = null
    }
    fun releaseAll() { keys.clear(); axes.clear() }
    fun held(): Set<PadFunction> = (keys.values.flatMap { it.values } + axes.values.flatten()).toSet()
    fun buttons(bits: (PadFunction) -> Int): Int {
        if (!fcPorts) return held().fold(0) { acc, f -> acc or bits(f) }
        fun port(i: Int): Int {
            val id = ports[i] ?: return 0
            var mask = 0
            keys[id]?.values?.forEach { mask = mask or bits(it) }
            axes[id]?.forEach { mask = mask or bits(it) }
            return mask and 0xff
        }
        return port(0) or (port(1) shl 16)
    }
    fun devices(): Set<Int> = keys.keys + axes.keys
}

/** Where MainActivity sends controller events. Handlers run on the main thread. */
object GamepadHub {
    /** Game screen: returns true when the event was used (it is then not passed on). */
    @Volatile var game: ((KeyEvent) -> Boolean)? = null
    @Volatile var motion: ((MotionEvent) -> Boolean)? = null
    /** Binding dialog: receives the next key from a real device; returns true to consume. */
    @Volatile var binder: ((KeyEvent) -> Boolean)? = null
    /** Release this device's keys. Keep its FC port only on a still-connected controller refresh. */
    @Volatile var deviceGone: ((device: Int, keepPort: Boolean) -> Unit)? = null
    /** E6-B: the controller test page, while open (outside a game): sees every controller event first. */
    @Volatile var testerKey: ((KeyEvent) -> Boolean)? = null
    @Volatile var testerMotion: ((MotionEvent) -> Boolean)? = null
    @Volatile var testerGone: ((Int) -> Unit)? = null

    fun onKey(e: KeyEvent): Boolean {
        binder?.let { if (it(e)) return true }
        testerKey?.let { if (it(e)) return true }
        return game?.invoke(e) == true
    }
    fun onMotion(e: MotionEvent): Boolean { testerMotion?.let { if (it(e)) return true }; return motion?.invoke(e) == true }
    fun onDeviceGone(id: Int, keepPort: Boolean = false) { testerGone?.invoke(id); deviceGone?.invoke(id, keepPort) }

    /**
     * E3-D: physical controllers connected now (ids), kept by MainActivity from the input-device callbacks on the main
     * thread. [padsChanged] gets the new count whenever a controller comes or goes (the game screen's auto pause).
     */
    val pads: MutableSet<Int> = java.util.Collections.synchronizedSet(LinkedHashSet())
    @Volatile var padsChanged: ((Int) -> Unit)? = null
    fun padAdded(id: Int) { if (pads.add(id)) padsChanged?.invoke(pads.size) }
    fun padRemoved(id: Int) { if (pads.remove(id)) padsChanged?.invoke(pads.size) }

    /** A real (not virtual) device with game-controller sources. */
    fun isPad(d: android.view.InputDevice?): Boolean {
        if (d == null || d.isVirtual) return false
        val s = d.sources
        return s and android.view.InputDevice.SOURCE_GAMEPAD == android.view.InputDevice.SOURCE_GAMEPAD ||
            s and android.view.InputDevice.SOURCE_JOYSTICK == android.view.InputDevice.SOURCE_JOYSTICK
    }
}
