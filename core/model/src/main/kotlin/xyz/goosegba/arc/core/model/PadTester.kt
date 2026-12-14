// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

/**
 * E6-B (X-INPUT-04): what the controller test page shows, per device — keys held now (raw key codes, and the game
 * function the current mapping gives them), the raw stick / trigger / hat values, and when the device last sent
 * something. Plain numbers only (the page feeds it from KeyEvent / MotionEvent), so it is tested on the JVM.
 * Nothing is stored: the state lives only while the page is open.
 */
class PadTester {
    /** Axes shown; ids are android.view.MotionEvent.AXIS_* values. */
    enum class Axis(val id: Int, val label: String) {
        LX(0, "LX"), LY(1, "LY"), RX(11, "RX"), RY(14, "RY"),
        LT(17, "LT"), RT(18, "RT"), BRAKE(23, "Brake"), GAS(22, "Gas"), HAT_X(15, "HatX"), HAT_Y(16, "HatY"),
    }

    data class Device(
        val id: Int, val name: String, val real: Boolean,
        val keys: Set<Int> = emptySet(), val axes: Map<Axis, Float> = emptyMap(), val lastNs: Long = 0, val events: Long = 0,
    )

    private val devices = LinkedHashMap<Int, Device>()
    var version = 0L; private set

    fun all(): List<Device> = devices.values.toList()
    fun device(id: Int): Device? = devices[id]

    /** A device known to be connected (from the system device list), even before it sent anything. */
    fun connected(id: Int, name: String, real: Boolean) {
        if (devices[id] == null) { devices[id] = Device(id, name, real); version++ }
    }

    fun key(id: Int, name: String, real: Boolean, code: Int, down: Boolean, ns: Long) {
        val d = devices[id] ?: Device(id, name, real)
        devices[id] = d.copy(keys = if (down) d.keys + code else d.keys - code, lastNs = ns, events = d.events + 1)
        version++
    }

    /** [values] maps an axis id (MotionEvent.AXIS_*) to its value; unknown axes are ignored. */
    fun axes(id: Int, name: String, real: Boolean, values: Map<Int, Float>, ns: Long) {
        val d = devices[id] ?: Device(id, name, real)
        val m = d.axes.toMutableMap()
        for (a in Axis.entries) values[a.id]?.let { v -> if (v.isFinite()) m[a] = v.coerceIn(-1f, 1f) }
        devices[id] = d.copy(axes = m, lastNs = ns, events = d.events + 1)
        version++
    }

    /** The device went away: its card disappears, nothing stays held. */
    fun removed(id: Int) { if (devices.remove(id) != null) version++ }

    companion object {
        /** Stick position for the round preview: clamped into the unit circle. */
        fun circle(x: Float, y: Float): Pair<Float, Float> {
            val l = kotlin.math.sqrt(x * x + y * y)
            return if (l <= 1f) x to y else (x / l) to (y / l)
        }
    }
}
