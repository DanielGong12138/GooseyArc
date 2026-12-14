// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import xyz.goosegba.arc.core.gamedata.AtomicFiles
import xyz.goosegba.arc.core.gamedata.KeyValue
import java.io.File

/**
 * contentId → public folder name ("<名称>_<id>"), fixed the first time a game's folders are created (UNIFIED_STORAGE
 * §2: renaming the game only changes the shown name) and taken over from game.json on recovery. Private, atomic.
 */
class FolderRegistry(private val file: File) {
    private val map: MutableMap<String, String> = (if (file.isFile) runCatching { KeyValue.decode(file.readBytes()) }.getOrNull() else null).orEmpty().toMutableMap()

    @Synchronized fun folderFor(contentId: String, create: () -> String): String =
        map[contentId] ?: create().also { map[contentId] = it; save() }

    @Synchronized fun contentIdOf(folder: String): String? = map.entries.firstOrNull { it.value == folder }?.key

    /** Recovery: an existing public folder of [contentId] (kept only when none is known yet). */
    @Synchronized fun adopt(contentId: String, folder: String) {
        if (map[contentId] == null) { map[contentId] = folder; save() }
    }

    @Synchronized fun all(): Map<String, String> = map.toMap()

    private fun save() = AtomicFiles.write(file, KeyValue.encode(map))
}
