// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import xyz.goosegba.arc.engine.api.Buttons

/**
 * X-INPUT-02 key lock ("Toggle Hold", E3-G). Pure Kotlin: which on-screen keys the player chose to keep pressed, and
 * the rules that make sure no key can stay pressed by accident.
 *
 * A lock target is a key of the current layout, by its slot id: a game key (A, B, X, Y, L, R, SELECT, START), a key
 * added in the editor (single key, combination, turbo — a turbo key keeps pulsing exactly as if its finger stayed on it),
 * or one D-pad direction ([DPAD_UP] …). Function keys (menu, rewind, fast-forward, ⇅) are never lockable.
 *
 * Locks live only while the game runs: every pause, background, exit, core restart, layout change and controller loss
 * releases all of them ([releaseAll]); they are never saved. A new touch on a locked key releases that key (its finger
 * then holds it normally until it lifts); the in-game bar releases all of them at once.
 */
class KeyLocks {
    private val ids = LinkedHashSet<String>()

    /** Locked targets in the order they were chosen. */
    val locked: Set<String> get() = ids

    val isEmpty: Boolean get() = ids.isEmpty()

    /** Replaces the locks with what the player confirmed in the picker; impossible targets are dropped. */
    fun set(targets: Collection<String>, lockable: Set<String>) {
        ids.clear()
        for (t in targets) if (t in lockable) add(t)
    }

    /** Locks or unlocks one target. Locking a D-pad direction drops the opposite one (both can never be held). */
    fun toggle(id: String): Boolean = if (ids.remove(id)) false else { add(id); true }

    private fun add(id: String) {
        opposite(id)?.let { ids.remove(it) }
        ids.add(id)
    }

    fun unlock(id: String): Boolean = ids.remove(id)

    /** Releases every lock; returns whether anything was locked. */
    fun releaseAll(): Boolean = if (ids.isEmpty()) false else { ids.clear(); true }

    /** D-pad bits held by locks. */
    fun dpadBits(): Int = ids.fold(0) { b, id -> b or (DIRS[id] ?: 0) }

    /** Locked D-pad directions exist (a new touch on the D-pad releases all of them). */
    val hasDpad: Boolean get() = ids.any { it in DIRS }

    /** Keeps only targets that still exist on the screen; returns whether any lock was dropped. */
    fun retain(lockable: Set<String>): Boolean = ids.retainAll(lockable)

    companion object {
        const val DPAD_UP = "DPAD_UP"
        const val DPAD_DOWN = "DPAD_DOWN"
        const val DPAD_LEFT = "DPAD_LEFT"
        const val DPAD_RIGHT = "DPAD_RIGHT"
        val DIRS = linkedMapOf(DPAD_UP to Buttons.UP, DPAD_DOWN to Buttons.DOWN, DPAD_LEFT to Buttons.LEFT, DPAD_RIGHT to Buttons.RIGHT)

        fun opposite(id: String): String? = when (id) {
            DPAD_UP -> DPAD_DOWN; DPAD_DOWN -> DPAD_UP; DPAD_LEFT -> DPAD_RIGHT; DPAD_RIGHT -> DPAD_LEFT; else -> null
        }

        /** The D-pad direction of one D-pad bit (a tap in the picker uses 4-way bits). */
        fun dirOf(bit: Int): String? = DIRS.entries.firstOrNull { it.value == bit }?.key

        /** Game keys that may be locked. */
        val GAME_KEYS = setOf(PadKey.A, PadKey.B, PadKey.X, PadKey.Y, PadKey.L, PadKey.R, PadKey.SELECT, PadKey.START)

        /** Whether a key of the layout may be locked (the D-pad is locked per direction, see [DIRS]). */
        fun lockable(key: PadKey?, custom: CustomKey?): Boolean =
            if (key != null) key in GAME_KEYS else custom != null && custom.bits != 0

        /** Every lock target of these slots (the D-pad contributes its four directions). */
        fun targets(slots: List<KeySlotRef>): Set<String> {
            val out = LinkedHashSet<String>()
            for (s in slots) {
                if (s.key == PadKey.DPAD) out += DIRS.keys
                else if (lockable(s.key, s.custom)) out += s.id
            }
            return out
        }
    }
}

/** What [KeyLocks.targets] needs of a slot (the Compose [KeySlot] provides it; tests build it directly). */
data class KeySlotRef(val id: String, val key: PadKey?, val custom: CustomKey?)

/** Display label of a lock target for the in-game bar and the picker (D-pad directions as arrows). */
fun lockLabel(id: String, slots: List<KeySlotRef>): String = when (id) {
    KeyLocks.DPAD_UP -> "↑"; KeyLocks.DPAD_DOWN -> "↓"; KeyLocks.DPAD_LEFT -> "←"; KeyLocks.DPAD_RIGHT -> "→"
    else -> slots.firstOrNull { it.id == id }?.let { it.custom?.shown ?: it.key?.label } ?: id
}

/** Game bits held by [locks] on these slots: (steady bits, turbo bits). Turbo bits pulse like a held turbo key. */
fun lockedBits(locks: Set<String>, slots: List<KeySlotRef>): Pair<Int, Int> {
    var steady = 0
    var turbo = 0
    for (id in locks) {
        KeyLocks.DIRS[id]?.let { steady = steady or it; continue }
        val s = slots.firstOrNull { it.id == id } ?: continue
        if (!KeyLocks.lockable(s.key, s.custom)) continue
        if (s.custom?.kind == CustomKind.TURBO) turbo = turbo or s.custom.bits
        else steady = steady or (s.key?.bits ?: s.custom?.bits ?: 0)
    }
    return steady to turbo
}

/** What the pad sends: fingers and locks together; every turbo bit (finger or lock) is on only in the pulse's on-phase. */
fun padButtons(fingerBits: Int, fingerTurbo: Int, lockSteady: Int, lockTurbo: Int, turboOn: Boolean): Int =
    fingerBits or lockSteady or (if (turboOn) fingerTurbo or lockTurbo else 0)
