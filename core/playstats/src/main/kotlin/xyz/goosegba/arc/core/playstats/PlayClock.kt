// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.playstats

/**
 * The one rule that decides when play time runs (X-LIB-01), apart from the game screen so that it can be checked with a
 * test clock: the clock runs only while
 *  - the core is in its running state ([core]; pause, menus, editors and tool sheets put it out of it),
 *  - the core has already produced its first frame ([firstFrame]; loading and the boot screen before it are not play),
 *  - the app is in the foreground ([foreground]; going to the background stops the clock even before the core has
 *    finished pausing).
 * Every change is passed to the [PlayTracker], which measures with the monotonic clock only.
 */
class PlayClock(private val tracker: PlayTracker) {
    var core = false; private set
    var firstFrame = false; private set
    var foreground = true; private set

    val counting: Boolean get() = core && firstFrame && foreground

    @Synchronized fun core(running: Boolean) { core = running; apply() }
    /** The first frame of the core; it stays seen for the rest of the session. */
    @Synchronized fun firstFrame() { firstFrame = true; apply() }
    @Synchronized fun foreground(on: Boolean) { foreground = on; apply() }

    private fun apply() = tracker.setRunning(counting)
}
