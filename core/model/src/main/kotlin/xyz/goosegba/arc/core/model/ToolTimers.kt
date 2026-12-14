// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

/*
 * E6-E timers. Plain values driven by a monotonic clock the caller passes in (SystemClock.elapsedRealtime on the
 * device: keeps counting while the app is in the background or the screen is off, never jumps with the wall clock).
 * They know nothing about the game: no link to the in-game timed pause (E3-E), to game pause or to speed.
 * Rotation / process restore: the whole state is the few numbers in toText(), restored with fromText().
 */

/** Stopwatch with laps. [base] is the time already counted before the current run; [since] the clock when it started running. */
data class Stopwatch(val running: Boolean = false, val base: Long = 0, val since: Long = 0, val laps: List<Long> = emptyList()) {
    fun elapsed(now: Long): Long = base + if (running) (now - since).coerceAtLeast(0) else 0
    fun start(now: Long) = if (running) this else copy(running = true, since = now)
    fun pause(now: Long) = if (!running) this else copy(running = false, base = elapsed(now))
    fun reset() = Stopwatch()
    /** Records the total time at this moment; [lapTimes] gives each lap's own length. */
    fun lap(now: Long) = if (elapsed(now) == 0L) this else copy(laps = laps + elapsed(now))
    val lapTimes: List<Long> get() = laps.mapIndexed { i, t -> t - (if (i == 0) 0 else laps[i - 1]) }

    fun toText(): String = listOf(if (running) 1 else 0, base, since).joinToString(",") + ";" + laps.joinToString(",")
    companion object {
        const val MAX_LAPS = 999
        fun fromText(s: String?): Stopwatch = runCatching {
            val (a, b) = s!!.split(";", limit = 2)
            val f = a.split(",").map { it.toLong() }
            Stopwatch(f[0] == 1L, f[1].coerceAtLeast(0), f[2], if (b.isEmpty()) emptyList() else b.split(",").map { it.toLong() }.take(MAX_LAPS))
        }.getOrDefault(Stopwatch())
    }
}

/** Countdown of [total] ms. Finished once remaining reaches 0; the moment is [finishedAt] on the same clock. */
data class Countdown(val total: Long = 0, val running: Boolean = false, val left: Long = 0, val since: Long = 0) {
    fun remaining(now: Long): Long = if (running) (left - (now - since)).coerceAtLeast(0) else left
    fun finished(now: Long): Boolean = total > 0 && remaining(now) == 0L
    /** Clock time when it reaches 0 (only while running). */
    val finishedAt: Long? get() = if (running) since + left else null
    fun set(ms: Long) = Countdown(total = ms.coerceIn(0, MAX), left = ms.coerceIn(0, MAX))
    fun start(now: Long) = if (running || left == 0L) this else copy(running = true, since = now)
    fun pause(now: Long) = if (!running) this else copy(running = false, left = remaining(now))
    fun reset() = copy(running = false, left = total)

    fun toText(): String = listOf(total, if (running) 1 else 0, left, since).joinToString(",")
    companion object {
        /** 99 h 59 min 59 s. */
        const val MAX = ((99 * 60 + 59) * 60 + 59) * 1000L
        fun fromText(s: String?): Countdown = runCatching {
            val f = s!!.split(",").map { it.toLong() }
            Countdown(f[0].coerceIn(0, MAX), f[1] == 1L, f[2].coerceIn(0, MAX), f[3])
        }.getOrDefault(Countdown())

        /** "h:mm:ss" / "mm:ss" / "ss" typed by the player → ms; null if not a valid time. */
        fun parse(text: String): Long? {
            val parts = text.trim().split(":")
            if (parts.isEmpty() || parts.size > 3 || parts.any { it.isEmpty() || it.length > 3 || !it.all(Char::isDigit) }) return null
            val n = parts.map { it.toLong() }
            if (n.size >= 2 && n.drop(1).any { it > 59 }) return null
            val sec = n.fold(0L) { acc, v -> acc * 60 + v }
            return if (sec in 1..MAX / 1000) sec * 1000 else null
        }
    }
}

/** One saved timing ("计时记录"): what was timed, how long, when (wall clock, for the player only), optional laps. */
data class TimeEntry(val kind: String, val ms: Long, val wallMs: Long, val label: String = "", val laps: List<Long> = emptyList())

object TimeLog {
    const val KEY = "toolTimeLog"
    const val MAX = 200

    fun add(list: List<TimeEntry>, e: TimeEntry): List<TimeEntry> = (listOf(e) + list).take(MAX)

    /** One line per entry, fields separated by tabs; label is cleaned of tabs / newlines. Unknown lines are skipped. */
    fun toText(list: List<TimeEntry>): String = "v1\n" + list.joinToString("\n") {
        listOf(it.kind, it.ms, it.wallMs, it.label.replace(Regex("[\\t\\r\\n]"), " ").take(60), it.laps.joinToString(",")).joinToString("\t")
    }

    fun fromText(s: String?): List<TimeEntry> {
        if (s.isNullOrEmpty() || !s.startsWith("v1")) return emptyList()
        return s.lineSequence().drop(1).mapNotNull { line ->
            val f = line.split("\t")
            if (f.size < 5) null else runCatching {
                TimeEntry(f[0], f[1].toLong(), f[2].toLong(), f[3], if (f[4].isEmpty()) emptyList() else f[4].split(",").map { it.toLong() })
            }.getOrNull()
        }.take(MAX).toList()
    }

    /** 1:02:03.45 / 2:03.45 (hundredths). */
    fun format(ms: Long): String {
        val cs = (ms.coerceAtLeast(0) / 10) % 100; val s = ms / 1000
        val h = s / 3600; val m = (s / 60) % 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d.%02d".format(h, m, sec, cs) else "%d:%02d.%02d".format(m, sec, cs)
    }
}
