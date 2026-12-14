// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/**
 * E3-B quick save / quick load settings.
 *
 * Both work on the existing ten slots ([xyz.goosegba.arc.core.gamedata.SlotStore], slot 0 = the quick slot), so the
 * vault lock, the `.prev` copy and the vault history apply to quick saves exactly as to every other save.
 *
 * - The default for all games is one portable setting ([KEY], Settings/settings.json, full backup, recovery).
 * - A game can choose its own slots; they live in that game's prefs (Settings/Games/.../prefs.txt, also in the backup).
 *   A game without its own choice follows the default.
 * - [confirmLoad]: quick load asks before it replaces the progress (anti-mis-touch; on by default).
 * - [protectBeforeLoad]: the progress just before a load is kept once, so the load can be undone (on by default).
 */
data class QuickSlotConfig(
    val save: Int = 0,
    val load: Int = 0,
    val confirmLoad: Boolean = true,
    val protectBeforeLoad: Boolean = true,
) {
    init { require(save in SLOTS && load in SLOTS) }

    /** Flat JSON (no nesting, no strings), written and read here so the rules run without Android. */
    fun toJson(): String = """{"v":1,"save":$save,"load":$load,"confirm":$confirmLoad,"protect":$protectBeforeLoad}"""

    companion object {
        val SLOTS = 0..9
        const val KEY = "quickSlots.default"

        /** Anything missing, unknown or out of range falls back to the default; never fails. */
        fun fromJson(s: String?): QuickSlotConfig {
            if (s.isNullOrBlank()) return QuickSlotConfig()
            val body = s.trim()
            if (!body.startsWith("{") || !body.endsWith("}")) return QuickSlotConfig()
            val d = QuickSlotConfig()
            fun int(k: String) = Regex(""""$k"\s*:\s*(-?\d{1,9})(?=\s*[,}])""").find(body)?.groupValues?.get(1)?.toIntOrNull()
            fun bool(k: String) = Regex(""""$k"\s*:\s*(true|false)(?=\s*[,}])""").find(body)?.groupValues?.get(1)?.toBooleanStrictOrNull()
            return QuickSlotConfig(
                save = int("save")?.takeIf { it in SLOTS } ?: d.save,
                load = int("load")?.takeIf { it in SLOTS } ?: d.load,
                confirmLoad = bool("confirm") ?: d.confirmLoad,
                protectBeforeLoad = bool("protect") ?: d.protectBeforeLoad,
            )
        }

        /** A per-game slot value from prefs; null = not set (or not usable) = follow the default. */
        fun gameSlot(v: String?): Int? = v?.trim()?.toIntOrNull()?.takeIf { it in SLOTS }

        /** The slots used in one game: its own choice where it has one, otherwise the default. */
        fun resolve(default: QuickSlotConfig, gameSave: String?, gameLoad: String?): QuickSlotConfig =
            default.copy(save = gameSlot(gameSave) ?: default.save, load = gameSlot(gameLoad) ?: default.load)
    }
}
