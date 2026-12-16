// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Hundredths of normal speed. Only persistent choices belong to the cartridge. */
internal data class SpeedConfig(
    val percent: Int = NORMAL,
    val slow: Int = 50,
    val muteSlow: Boolean = true,
    val showButton: Boolean = true,
) {
    fun select(rate: Int): SpeedConfig {
        val p = rate.coerceIn(MIN, MAX)
        return copy(percent = p, slow = if (p < NORMAL) p else slow)
    }

    fun toggleSlow() = select(if (percent < NORMAL) NORMAL else slow)
    fun effective(slowHeld: Boolean, fastHeld: Boolean, fastRate: Int): Int = when {
        slowHeld -> slow
        fastHeld -> maxOf(percent, fastRate.coerceIn(2, 16) * NORMAL)
        else -> percent
    }
    fun encode() = listOf(percent, slow, if (muteSlow) 1 else 0, if (showButton) 1 else 0).joinToString(",")

    companion object {
        const val KEY = "gameSpeed.v1"
        const val NORMAL = 100
        const val MIN = 10
        const val MAX = 1600
        val presets = listOf(10, 20, 25, 50, 75, 90, 100, 150, 200, 300, 400, 500, 600, 800, 1200, 1600)

        // Half the travel is reserved for precision below 1×. The upper half is logarithmic.
        fun slider(rate: Int): Float = if (rate <= 100) (rate - MIN) / 180f
            else (0.5 + kotlin.math.log2(rate / 100.0) / 8).toFloat()

        fun fromSlider(position: Float): Int {
            val x = position.coerceIn(0f, 1f)
            val raw = if (x <= .5f) MIN + x * 180.0 else 100 * Math.pow(2.0, (x - .5) * 8)
            return (raw + .5).toInt().coerceIn(MIN, MAX)
        }

        fun decode(text: String?): SpeedConfig {
            val fields = text?.split(',') ?: return SpeedConfig()
            if (fields.size != 4 || fields[2] !in listOf("0","1") || fields[3] !in listOf("0","1")) return SpeedConfig()
            val p = fields[0].toIntOrNull()?.takeIf { it in MIN..MAX } ?: return SpeedConfig()
            val slow = fields[1].toIntOrNull()?.takeIf { it in MIN until NORMAL } ?: return SpeedConfig()
            return SpeedConfig(p, slow, fields[2] == "1", fields[3] == "1")
        }

        private val decimal = Regex("""(?:[0-9]{1,2}(?:[.,][0-9]{1,2})?|[.,][0-9]{1,2})""")
        fun parse(input: String): Int? {
            val raw = input.trim().replace(',', '.')
            if (!decimal.matches(raw)) return null
            val whole = raw.substringBefore('.').toIntOrNull() ?: 0
            val hundredths = raw.substringAfter('.', "").padEnd(2, '0').toInt()
            return (whole * NORMAL + hundredths).takeIf { it in MIN..MAX }
        }

        fun number(rate: Int): String {
            val fraction = (rate % NORMAL).toString().padStart(2, '0').trimEnd('0')
            return (rate / NORMAL).toString() + if (fraction.isEmpty()) "" else ".$fraction"
        }
    }
}

/** One tick per nominal display period. Begin immediately and carry only the fractional excess.
 * A 0.1× tick produces one real frame then nine holds. No invented CPU or video frames. */
internal class SpeedClock {
    var credit = 0
        private set
    private var previous = 0

    fun reset() { credit = 0; previous = 0 }

    fun batch(rate: Int): Int {
        if (rate != previous) { credit = 0; previous = rate }
        val need = rate - credit
        val frames = (need + 99) / 100
        credit = frames * 100 - need
        return frames
    }
}

/** Lock-free requests are consumed on the emulation thread. A key repeat never starts free running. */
internal class FrameAdvance {
    private val requests = java.util.concurrent.atomic.AtomicInteger(-1)
    val active get() = requests.get() >= 0
    val waiting get() = requests.get() == 0
    fun enter() { requests.compareAndSet(-1, 0) }
    fun leave() { requests.set(-1) }
    fun cancelPending() { requests.updateAndGet { if (it < 0) -1 else 0 } }
    fun request() { requests.updateAndGet { (it.coerceAtLeast(0) + 1).coerceAtMost(8) } }
    fun consume(): Boolean = requests.getAndUpdate { if (it > 0) it - 1 else it } > 0
}

/** Guarded by this instance along with the runtime's held masks. Never retain
 * opposite directions from separate taps, including FC controller two. */
internal class SpeedTaps {
    private var edges = 0
    // Keep unobserved touch presses separate until UP (commit), CANCEL (drop)
    // or the first guest frame. A controller can press the very same button.
    private var pendingPad = 0
    private fun opposite(bits: Int) =
        ((bits and 0x00500050) shl 1) or ((bits and 0x00A000A0) ushr 1)

    fun press(rising: Int, latch: Boolean) {
        if (rising == 0) return
        val keep = opposite(rising).inv()
        edges = edges and keep
        pendingPad = pendingPad and keep
        if (latch) edges = edges or rising
    }

    fun pad(previous: Int, current: Int, latch: Boolean) {
        if (previous == current) return
        val released = pendingPad and current.inv()
        pendingPad = pendingPad and current
        if (released != 0) press(released, true)
        val rising = current and previous.inv()
        if (latch) pendingPad = pendingPad or rising else press(rising, false)
    }

    fun cancelPad() { pendingPad = 0 }
    fun take(): Int {
        val result = (edges and opposite(pendingPad).inv()) or pendingPad
        edges = 0
        pendingPad = 0
        return result
    }
    @Synchronized fun clear() { edges = 0; pendingPad = 0 }
}
