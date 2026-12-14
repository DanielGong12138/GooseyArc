// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import xyz.goosegba.arc.core.gamedata.AtomicFiles
import xyz.goosegba.arc.core.gamedata.KeyValue
import java.io.File

/**
 * D-110: content ids whose data stays on this device only — the built-in development demo cards (library rows marked
 * `isDemo`, never a game the player imported). Their files are not mapped to public paths (no sync, no recovery, no
 * adoption from a backup) and the full backup does not collect them, so demo data can neither reach the player's public
 * folder nor a player's backup. The mark comes from the data's own source flag (set by the caller), never from a name.
 * Kept privately (atomic) so it still holds after the demo rows were removed from the library while their folders remain.
 * Marks are only ever added; nothing here deletes data or sync records.
 */
class LocalOnlyIds(private val file: File) {
    private val map: MutableMap<String, String> = (if (file.isFile) runCatching { KeyValue.decode(file.readBytes()) }.getOrNull() else null).orEmpty().toMutableMap()

    @Synchronized fun contains(contentId: String): Boolean = map.containsKey(contentId)

    /** Marks [contentId] as local-only for [reason] (e.g. "demo"); returns true when it was new. */
    @Synchronized fun mark(contentId: String, reason: String): Boolean {
        if (map.containsKey(contentId)) return false
        map[contentId] = reason
        AtomicFiles.write(file, KeyValue.encode(map))
        return true
    }

    @Synchronized fun all(): Map<String, String> = map.toMap()

    /** True while nothing is marked (every release build): lets the sync engine skip the per-path check. */
    @Synchronized fun isEmpty(): Boolean = map.isEmpty()
}
