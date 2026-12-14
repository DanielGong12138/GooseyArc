// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import xyz.goosegba.arc.core.gamedata.AtomicFiles
import xyz.goosegba.arc.core.gamedata.KeyValue
import java.io.File

/**
 * Game files the app copied into private storage before the unified storage existed (`files/roms/<hash>.<ext>`)
 * and their place in `ROMs/<平台>/<文件名>` (X-STORE-08, migration only). New copy-imports go straight to the
 * public ROMs folder and are read in place, so they never appear here. ROM files are never deleted by sync.
 */
class RomMapping(private val index: File) : Mapping {
    private val map: MutableMap<String, String> = (if (index.isFile) runCatching { KeyValue.decode(index.readBytes()) }.getOrNull() else null).orEmpty().toMutableMap()

    @Synchronized fun register(publicPath: String, private: File) {
        if (map[publicPath] == private.absolutePath) return
        map[publicPath] = private.absolutePath
        AtomicFiles.write(index, KeyValue.encode(map))
    }

    @Synchronized override fun publicPath(private: File): String? = map.entries.firstOrNull { it.value == private.absolutePath }?.key

    @Synchronized override fun source(path: String): SyncSource? {
        val f = map[path]?.let(::File) ?: return null
        // A ROM that disappeared privately is NOT deleted publicly: the source reports the old file as present only when it is.
        if (!f.isFile) return SyncSource(open = { null }, importer = null)
        return SyncSource(open = { openOrNull(f) }, size = { f.length() }, validate = null, importer = null)
    }
}
