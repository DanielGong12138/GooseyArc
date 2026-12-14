// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.StateContainer
import xyz.goosegba.arc.core.gamedata.StateDecode
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.GameRef
import xyz.goosegba.arc.core.storage.StorageCore
import xyz.goosegba.arc.core.storage.StoragePaths
import java.io.File
import java.io.InputStream

/** A file that does not live in the private data folders (screenshots in the public folder / MediaStore). */
class ExtraSource(val path: String, val category: Category, val contentId: String?, val size: Long, val open: () -> InputStream?)

/** What a backup run wrote and skipped. */
data class CollectResult(val manifest: Manifest, val skipped: List<String>)

/**
 * Collects a full personal backup from the AUTHORITATIVE private copies of the unified storage (E2-A): per-game data
 * through the same mapping the sync uses (so the paths inside the backup are the public paths), the generated files
 * (library, albums, notes, play history, layouts, settings, controllers, deletion record) from the private mirror, covers
 * and background images from their private folders, and [extras] (screenshots) from wherever they are. Temp files,
 * fall-back copies (`.prev`), space reserves, ROMs, logs and exports are never included.
 *
 * Every save file is read with [BackupWriter.addStable] (committed file, version stamp unchanged during the read).
 */
class BackupCollector(
    private val core: StorageCore,
    private val gamedataRoot: File,
    private val coversDir: File?,
    private val backgroundsDir: File?,
    /** Current core of a platform (for the manifest: core type and version); null when none is available. */
    private val currentCore: (Platform) -> CoreStamp?,
) {
    /** Content ids with private data, and the game each belongs to (library, adopted, or read from a save state). */
    fun games(): Map<String, GameRef> {
        val out = LinkedHashMap<String, GameRef>()
        for (d in gamedataRoot.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }) {
            val cid = d.name
            val ref = core.knownGame(cid) ?: refFromStates(d)?.also { core.adoptGame(it) }?.let { core.knownGame(cid) } ?: continue
            out[cid] = ref
        }
        return out
    }

    /** A game no longer in the library: its title and platform from any of its save states. */
    private fun refFromStates(dir: File): GameRef? {
        val files = (File(dir, "states").listFiles().orEmpty().toList() + File(dir, "resume").listFiles().orEmpty().toList())
            .filter { it.isFile && it.name.endsWith("." + StateContainer.EXTENSION) }
        for (f in files) {
            val d = runCatching { StateContainer.decode(f.readBytes()) }.getOrNull() as? StateDecode.Ok ?: continue
            val h = d.file.header
            if (h.contentId != dir.name) continue
            return GameRef(h.contentId, h.gameTitle.ifBlank { "game" }, h.platform, h.core.id, h.core.isTestCore)
        }
        return null
    }

    /**
     * The manifest entry of a game. coreId / testCore are the GAME's own core assignment, because they decide where its
     * files lie (`core-<id>/` for a development core): a different core that happens to be current on this device must
     * not change them, or the files could not be placed again on restore. The version is added when the current core
     * of the platform is that core.
     */
    fun gameEntry(ref: GameRef): GameEntry {
        val c = currentCore(ref.platform)
        val coreId = ref.coreId.ifEmpty { c?.id ?: "" }
        val version = c?.takeIf { it.id == coreId }?.version
        return GameEntry(ref.contentId, ref.title, ref.platform.name, ref.folder ?: StoragePaths.gameFolder(ref), coreId, version, ref.coreTestOnly)
    }

    fun collect(writer: BackupWriter, chosen: Set<Category>, extras: List<ExtraSource> = emptyList(), mirrorFilter: (String) -> Boolean = { true }): CollectResult {
        val cats = BackupFormat.expand(chosen)
        val skipped = ArrayList<String>()
        val games = games()
        // 1. per-game data (saves, states, SAV backups, continue points, cheats, per-game prefs, vault files)
        for ((cid, ref) in games) {
            val dirs = LinkedHashSet<String>()
            for ((f, path) in core.gameMap.allFor(cid).sortedBy { it.second }) {
                val c = BackupFormat.classify(path) ?: continue
                if (c !in cats) continue
                if (c == Category.SETTINGS && !path.endsWith("/prefs.txt")) continue
                val ok = writer.addStable(path, c, cid, f, extra = { b -> stateExtra(c, b) })
                if (!ok && f.isFile) skipped += path
                if (ok && c != Category.SETTINGS) dirs += path.substringBeforeLast('/')
            }
            // game.json next to the data, so the backup's folders can be recognised like the public folder's
            if (Category.GAME_INFO in cats) {
                val info = StoragePaths.gameInfo(ref).toByteArray(Charsets.UTF_8)
                for (d in dirs) writer.addBytes(d + "/" + StoragePaths.GAME_INFO, Category.GAME_INFO, cid, info)
            }
        }
        // 2. generated files from the private mirror (the same bytes the public folder gets)
        val mirror = core.mirror.dir
        mirror.walkTopDown().filter { it.isFile && !it.name.startsWith(".tmp-") }.sortedBy { it.path }.forEach { f ->
            val path = f.relativeTo(mirror).invariantSeparatorsPath
            val c = BackupFormat.classify(path) ?: return@forEach
            if (c == Category.GAME_INFO || c !in cats || !mirrorFilter(path)) return@forEach
            val bytes = f.readBytes()
            writer.addBytes(path, c, if (c == Category.NOTES) notesGame(bytes) else null, bytes)
        }
        // 3. covers and background images (one-to-one folders)
        if (Category.COVERS in cats) coversDir?.listFiles()?.filter { it.isFile && it.name.endsWith(".png") }?.sortedBy { it.name }?.forEach { f ->
            val p = core.mappings.publicPath(f) ?: return@forEach
            if (BackupFormat.classify(p) == Category.COVERS) writer.addStream(p, Category.COVERS, null, f.length()) { f.inputStream() }
        }
        if (Category.BACKGROUNDS in cats) backgroundsDir?.listFiles()?.filter { it.isFile }?.sortedBy { it.name }?.forEach { f ->
            val p = core.mappings.publicPath(f) ?: return@forEach
            if (BackupFormat.classify(p) == Category.BACKGROUNDS) writer.addStream(p, Category.BACKGROUNDS, null, f.length()) { f.inputStream() }
        }
        // 4. extras (screenshots)
        for (x in extras) {
            if (x.category !in cats) continue
            val ok = runCatching { writer.addStream(x.path, x.category, x.contentId, x.size, x.open) }.getOrElse { e -> skipped += "${x.path}: ${e.message}"; false }
            if (!ok) skipped += x.path
        }
        if (Category.DEX_PACKS in chosen) writer.note("DEX_PACKS: this version has no approved user packs to back up")
        skipped.forEach { writer.note("not backed up: $it") }
        val m = writer.finish(chosen, games.values.map { gameEntry(it) })
        return CollectResult(m, skipped)
    }

    private fun notesGame(b: ByteArray): String? = runCatching { (MiniJson.parse(b.toString(Charsets.UTF_8)) as? Map<*, *>)?.str("gameId") }.getOrNull()

    private fun stateExtra(c: Category, b: ByteArray): Map<String, String> {
        if (c != Category.SAVE_STATES && c != Category.RESUME) return emptyMap()
        val d = StateContainer.decode(b) as? StateDecode.Ok ?: return emptyMap()
        val h = d.file.header
        return mapOf("coreId" to h.core.id, "coreVersion" to h.core.version, "coreAbi" to h.core.abi.toString(), "testCore" to h.core.isTestCore.toString(), "slot" to h.slot.toString(), "updatedAt" to h.updatedAt.toString())
    }
}
