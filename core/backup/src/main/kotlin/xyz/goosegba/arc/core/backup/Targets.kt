// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.StateContainer
import xyz.goosegba.arc.core.gamedata.StateDecode
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.GameRef
import xyz.goosegba.arc.core.storage.StorageCore
import java.io.File

/**
 * [FileTargets] over the unified storage: the backup path is mapped to its private file by the same rules as sync and
 * recovery; content is checked by the same public-file checks (save size rules, save-state container of this game,
 * text, image signature); save states are compared with the current core of their platform.
 */
class StorageTargets(
    private val core: StorageCore,
    private val currentCore: (Platform) -> CoreStamp?,
    private val isLocked: (path: String, target: File) -> Boolean = { _, _ -> false },
) : FileTargets {
    override fun adoptGame(g: GameEntry) {
        val p = runCatching { Platform.valueOf(g.platform) }.getOrNull() ?: return
        if (!g.contentId.matches(Regex("[0-9a-zA-Z-]{8,128}"))) return
        if (core.knownGame(g.contentId) != null) return
        val folder = g.folder.takeIf { xyz.goosegba.arc.core.backup.PathRules.safe(it) && !it.contains('/') }
        core.adoptGame(GameRef(g.contentId, g.title.ifBlank { "game" }, p, g.coreId, g.testCore, folder))
    }

    /** Paths of per-game data: only the game-data mapping may place them. */
    private fun gameData(path: String) = path.substringBefore('/') in GAME_FOLDERS || path.startsWith("Settings/Games/")

    private fun mapped(path: String): File? = if (gameData(path)) core.gameMap.privateFile(path) else core.mappings.privateFile(path)

    private fun sourceOf(path: String) = if (gameData(path)) core.gameMap.source(path) else core.mappings.source(path)

    override fun privateFile(path: String): File? = mapped(path)?.takeIf { f ->
        // never anything outside the app's own data folders
        val canon = f.canonicalPath
        listOf(core.gameMap.gamedataRoot, core.mirror.dir).plus(core.mappings.all.filterIsInstance<xyz.goosegba.arc.core.storage.DirMapping>().map { it.privateDir })
            .any { root -> canon.startsWith(root.canonicalPath + File.separator) }
    }

    override fun check(path: String, target: File, bytes: ByteArray): String? =
        sourceOf(path)?.validate?.invoke(bytes) ?: if (sourceOf(path) == null) "unknown file" else null

    override fun incompatible(path: String, bytes: ByteArray): String? {
        if (!path.endsWith("." + StateContainer.EXTENSION)) return null
        val h = (StateContainer.decode(bytes) as? StateDecode.Ok)?.file?.header ?: return null
        val cur = currentCore(h.platform) ?: return null // no core here to judge with: not called incompatible
        return when {
            h.core.id != cur.id || h.core.isTestCore != cur.isTestCore -> "made by ${h.core.name.ifEmpty { h.core.id }} ${h.core.version}; this device runs ${cur.name.ifEmpty { cur.id }} ${cur.version}"
            h.core.version != cur.version || h.core.abi != cur.abi -> "made by core version ${h.core.version}; this device has ${cur.version}"
            else -> null
        }
    }

    override fun locked(path: String, target: File): Boolean = isLocked(path, target)

    private companion object {
        val GAME_FOLDERS = setOf("Saves", "SaveStates", "SaveBackups", "Cheats")
    }
}
