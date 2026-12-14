// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.os.Build

/**
 * X-PERF-02 performance mode (E5-B): 性能优先 / 均衡 / 节能. Only front-end and scheduling choices the app may make
 * itself — no root, no CPU frequency, no vendor interface, no new permission. The emulation speed, the input, the
 * saves, the audio, the player's filters and the performance display (D-113 periods) are the same in every mode.
 * Each item has a measurable effect (E5_REPORT §4):
 *
 *  - core thread priority (nice): performance −8 (URGENT_DISPLAY), balanced −4 (DISPLAY, as before E5-B), saver 0;
 *  - frame pacing: performance sleeps to about 1 ms before the frame's time and waits the rest by yielding (lower
 *    wake-up lateness, more CPU); balanced and saver sleep the whole time (as before E5-B);
 *  - performance hint (Android 12+ `PerformanceHintManager`, public API): performance and balanced tell the system the
 *    frame period and each loop's real duration; saver does not; unavailable where the system offers no session;
 *  - display refresh while in game: performance asks for the highest refresh rate of the current resolution, balanced
 *    leaves the system's choice, saver asks for the lowest rate that is not below the game's own frame rate (the game
 *    picture rate is unchanged; menus and keys animate at that rate);
 *  - the ambient background samples the picture half as often in saver (it stays on, with the same look).
 *
 * Real gains (battery, temperature) on real cores are measured in the mGBA / melonDS integration phases.
 */
enum class PowerMode(val option: String) { PERFORMANCE("performance"), BALANCED("balanced"), SAVER("saver");

    /** Core thread nice value (Process.setThreadPriority). */
    val corePriority: Int get() = when (this) { PERFORMANCE -> -8; BALANCED -> -4; SAVER -> 0 }

    /** The priorities to try in order when the system refuses one (E5-B 收尾): never higher than [corePriority]. */
    val priorityFallbacks: List<Int> get() = listOf(corePriority, -4, 0).filter { it >= corePriority }.distinct()

    /**
     * Sets the first priority of [priorityFallbacks] the system accepts through [set] (throws when refused); returns
     * it, or null when none was accepted (the thread keeps what it had).
     */
    fun applyPriority(set: (Int) -> Unit): Int? = priorityFallbacks.firstOrNull { p -> runCatching { set(p) }.isSuccess }

    /** Sleep only to this long before the frame's time, then yield; 0 = sleep the whole time. */
    val spinNanos: Long get() = if (this == PERFORMANCE) 1_000_000L else 0L

    /** Report loop durations to the system's performance hint session (where there is one). */
    val performanceHint: Boolean get() = this != SAVER

    /** Multiplier of the ambient background's sampling period. */
    val ambientPeriodFactor: Int get() = if (this == SAVER) 2 else 1

    companion object {
        val DEFAULT = BALANCED

        /** Accepts the stored option ("performance" …) and the enum name; anything else is the default. */
        fun fromString(s: String?): PowerMode = entries.firstOrNull { it.option == s || it.name == s } ?: DEFAULT

        /**
         * The refresh rate to ask for, from the rates the display offers at the current resolution; null = leave the
         * system's choice. [gameFps] is the core's own frame rate: saver never goes below it.
         */
        fun refreshFor(mode: PowerMode, offered: List<Float>, gameFps: Double): Float? {
            val rates = offered.filter { it > 1f }.distinct().sorted()
            if (rates.size < 2) return null // one rate only: nothing to choose
            return when (mode) {
                PERFORMANCE -> rates.last()
                BALANCED -> null
                SAVER -> rates.firstOrNull { it + 0.5f >= gameFps } ?: rates.last()
            }
        }
    }
}

/** Whether the core loop reports to a system performance hint session. */
enum class HintState { OFF, ON, UNAVAILABLE }

/** One performance hint session for the core thread (Android 12+ public API). */
interface PowerHintSession {
    fun report(nanos: Long)
    fun close()
}

/** Opens [PowerHintSession]s; null where the system offers none (before Android 12, or no hint service). */
fun interface PowerHints {
    fun open(tid: Int, targetNanos: Long): PowerHintSession?

    companion object {
        fun of(context: Context): PowerHints = PowerHints { tid, target ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@PowerHints null
            val m = context.getSystemService(android.os.PerformanceHintManager::class.java) ?: return@PowerHints null
            val s = runCatching { m.createHintSession(intArrayOf(tid), target) }.getOrNull() ?: return@PowerHints null
            object : PowerHintSession {
                override fun report(nanos: Long) { if (nanos > 0) runCatching { s.reportActualWorkDuration(nanos) } }
                override fun close() { runCatching { s.close() } }
            }
        }
    }
}

/**
 * How late the core loop wakes up after a frame's time (ns), last [cap] frames. Written by the core thread only, read
 * by tests and the status line.
 */
class PacingStats(private val cap: Int = 512) {
    private val buf = LongArray(cap)
    private var n = 0
    private var pos = 0

    @Synchronized fun record(lateNanos: Long) { buf[pos] = lateNanos; pos = (pos + 1) % cap; if (n < cap) n++ }
    @Synchronized fun reset() { n = 0; pos = 0 }
    @Synchronized fun snapshot(): LongArray = LongArray(n) { buf[(pos - n + it + cap) % cap] }
}
