// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import xyz.goosegba.arc.core.gamedata.CheatLines.Kind
import xyz.goosegba.arc.core.gamedata.MemorySearch
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.CoreSession
import xyz.goosegba.arc.engine.api.MemoryRegion

/** Search only the work RAM that the platform's generated codes can actually address. */
internal object CheatSearch {
    fun read(platform: Platform, core: CoreSession): ByteArray? {
        if (core.info.isTestCore) {
            val size = core.saveRam()?.size ?: return null
            return core.readMemory(MemoryRegion.SAVE_RAM, 0, size)
        }
        val bytes = when (platform.filterGroup) {
            Platform.GB, Platform.GBC -> 8 * 1024
            Platform.GBA -> 256 * 1024
            Platform.FC -> 2048
            else -> return null
        }
        return core.readMemory(MemoryRegion.WORK_RAM, 0, bytes)
    }

    data class Draft(val name: String, val code: String, val kind: Kind?)

    fun draft(platform: Platform, testCore: Boolean, offset: Int, value: Long, width: Int): Draft {
        if (platform == Platform.FC) return Draft("0x%04X".format(offset),
            MemorySearch.fcRaw(offset, value, width).joinToString("\n"), Kind.FC_RAW)
        val gba = platform.filterGroup == Platform.GBA
        val base = if (gba) 0x02000000L else 0xC000L
        val code = if (gba) MemorySearch.gbaRaw(base, offset, value, width)
            else MemorySearch.gbGameShark(base.toInt(), offset, value, width).joinToString("\n")
        val kind = if (testCore) null else if (gba) Kind.GBA_RAW else Kind.GB_GAMESHARK
        return Draft("0x%X".format(base + offset), code, kind)
    }
}
