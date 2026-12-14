// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

/**
 * D-125 §十三 (M8-NOTE-01): which GBA save type was in force when each save state / continue point of this game was
 * made. A real core keeps the save chip type inside its snapshot (mGBA GBASavedataDeserialize), so loading a snapshot
 * made before the player changed the type brings the old type back for that run. The ledger lets the game ask first
 * instead of overriding the player's new choice silently.
 *
 * Kept in the game's prefs (key [KEY], "id:TYPE,id:TYPE"); the snapshot file format is unchanged. An id is the
 * snapshot's [StateHeader.stableId]. Entries are only written when the type changes (for the snapshots that exist at
 * that moment) and for snapshots made while a run uses an older type; a snapshot without an entry was made under the
 * current type. Nothing here deletes, converts or rewrites a snapshot or the SAV.
 */
class SaveTypeLedger(private val prefs: PrefsStore) {
    fun current(): GbaSaveType = GbaSaveType.parse(prefs[PrefsStore.GBA_SAVE_TYPE])

    fun all(): Map<String, GbaSaveType> = decode(prefs[KEY])

    /** The type recorded for [stableId] (null: made under the current type). */
    fun typeOf(stableId: String): GbaSaveType? = all()[stableId]

    /** The older type [stableId] would bring back, or null when it matches the current setting. */
    fun mismatch(stableId: String): GbaSaveType? = typeOf(stableId)?.takeIf { it != current() }

    /**
     * Before the type is changed from [previous]: every snapshot that exists now ([existingIds]) and has no entry yet was
     * made under [previous]. Entries equal to the new type are dropped (they match again).
     */
    fun beforeTypeChange(existingIds: Collection<String>, previous: GbaSaveType, next: GbaSaveType) {
        val m = all().toMutableMap()
        for (id in existingIds) if (id !in m) m[id] = previous
        m.entries.removeAll { it.value == next }
        m.keys.retainAll(existingIds.toSet()) // entries of snapshots that no longer exist are dropped
        prefs.set(KEY, encode(m).ifEmpty { null })
    }

    /** A snapshot [stableId] was made while this run used [type]; recorded only when that differs from the setting. */
    fun record(stableId: String, type: GbaSaveType) {
        val m = all().toMutableMap()
        if (type == current()) { if (m.remove(stableId) == null) return } else m[stableId] = type
        prefs.set(KEY, encode(m).ifEmpty { null })
    }

    companion object {
        const val KEY = "gbaStateTypes"

        internal fun encode(m: Map<String, GbaSaveType>) = m.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value.name}" }

        internal fun decode(s: String?): Map<String, GbaSaveType> {
            if (s.isNullOrBlank()) return emptyMap()
            val out = LinkedHashMap<String, GbaSaveType>()
            for (part in s.split(',')) {
                val i = part.lastIndexOf(':')
                if (i <= 0) continue
                val t = GbaSaveType.entries.firstOrNull { it.name == part.substring(i + 1) } ?: continue
                out[part.substring(0, i)] = t
            }
            return out
        }
    }
}
