// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import xyz.goosegba.arc.core.gamedata.AtomicFiles
import xyz.goosegba.arc.core.gamedata.SavRules
import xyz.goosegba.arc.core.gamedata.StateContainer
import xyz.goosegba.arc.core.gamedata.StateDecode
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/** Two-way mapping between private files and public paths, plus the checks before a public file may come back. */
interface Mapping : SyncResolver {
    /** Public path of a private file, or null when this mapping does not cover it (or it is never synced). */
    fun publicPath(private: File): String?

    /** Private file behind a public path (also when it no longer exists), or null. */
    fun privateFile(path: String): File? = null
}

internal fun openOrNull(f: File): InputStream? = try { if (f.isFile) f.inputStream() else null } catch (_: FileNotFoundException) { null }

internal fun fileSource(f: File, validate: ((ByteArray) -> String?)?, maxImport: Long, import: Boolean = true) = SyncSource(
    open = { openOrNull(f) },
    size = { if (f.isFile) f.length() else -1 },
    validate = validate,
    importer = if (import) { b -> AtomicFiles.write(f, b) } else null,
    maxImportBytes = maxImport,
)

/** Checks for files coming back from the public folder (X-STORE-13): size, format, game. Never runs anything. */
object PublicChecks {
    const val TEXT_MAX = 256L * 1024

    fun state(contentId: String): (ByteArray) -> String? = { b ->
        when (val d = StateContainer.decode(b)) {
            is StateDecode.Invalid -> "invalid save state (${d.problem})"
            is StateDecode.Ok -> if (d.file.header.contentId != contentId) "save state of another game" else null
        }
    }

    /** A save chip image is a power of two from 512 bytes (+16 bytes of clock data at most); anything else is not a save. */
    val sav: (ByteArray) -> String? = { b ->
        val n = b.size
        fun pow2(x: Int) = x >= 512 && (x and (x - 1)) == 0
        when {
            n == 0 -> "empty save"
            n > SavRules.MAX_SAV_BYTES -> "save too large"
            !(pow2(n) || pow2(n - 16) || pow2(n - 48)) -> "not a save file (size $n)"
            else -> null
        }
    }

    val text: (ByteArray) -> String? = { b ->
        if (b.size > TEXT_MAX) "file too large"
        else if (b.any { it == 0.toByte() }) "not a text file"
        else null
    }

    val image: (ByteArray) -> String? = { b -> if (imageExt(b) == null) "not a PNG / JPEG / WebP image" else null }

    /** "png" / "jpg" / "webp" from the file signature, null for anything else. */
    fun imageExt(b: ByteArray): String? = when {
        b.size >= 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte() -> "png"
        b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() -> "jpg"
        b.size >= 12 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "webp"
        else -> null
    }
}

/**
 * Per-game data under `<gamedata>/<contentId>/` (core:gamedata) ↔ the public game folders:
 *
 *     sav/game.sav, sav/game.sav.size   → Saves/<平台>/<名称>_<id>/
 *     states/slot-N.gadevstate, order    → SaveStates/…/        (fall-back `.prev`, reserve and temp files stay private)
 *     resume/resume.gadevstate           → SaveStates/…/resume.gadevstate
 *     backups/b-….sav (+ .meta)          → SaveBackups/…/
 *     cheats                             → Cheats/…/cheats.txt
 *     vault/meta.txt, vault/history.txt  → SaveStates/…/vault-meta.txt, vault-history.txt (E2: names, tags, notes, locks, history)
 *     prefs                              → Settings/Games/<平台>/<名称>_<id>/prefs.txt
 *
 * Every game folder also gets a game.json (written through [mirror]) so recovery can tell which game it is.
 */
/** E2 save vault files in each game's SaveStates folder. */
const val VAULT_META = "vault-meta.txt"
const val VAULT_HISTORY = "vault-history.txt"

class GameDataMapping(val gamedataRoot: File, games: (String) -> GameRef?, private val mirror: MirrorMapping, val folders: FolderRegistry) : Mapping {
    /** The game with its folder name fixed on first use (FolderRegistry). */
    private val games: (String) -> GameRef? = { cid -> games(cid)?.let { g -> g.copy(folder = folders.folderFor(cid) { StoragePaths.gameFolder(g) }) } }

    /** Private file (relative to `<gamedata>/<contentId>/`) behind a public file name of [kind], or null. */
    fun privateRel(kind: Kind, name: String, settingsGame: Boolean = false): String? = when {
        kind == Kind.SAVES && (name == "game.sav" || name == "game.sav.size") -> "sav/$name"
        kind == Kind.SAVE_STATES && name == "resume." + StateContainer.EXTENSION -> "resume/$name"
        kind == Kind.SAVE_STATES && (name == "order" || (name.startsWith("slot-") && name.endsWith("." + StateContainer.EXTENSION))) -> "states/$name"
        kind == Kind.SAVE_STATES && name == VAULT_META -> "vault/meta.txt"
        kind == Kind.SAVE_STATES && name == VAULT_HISTORY -> "vault/history.txt"
        kind == Kind.SAVE_BACKUPS && name.startsWith("b-") && (name.endsWith(".sav") || name.endsWith(".sav.meta")) -> "backups/$name"
        kind == Kind.CHEATS && name == "cheats.txt" -> "cheats"
        kind == Kind.SETTINGS && settingsGame && name == "prefs.txt" -> "prefs"
        else -> null
    }

    private fun rel(f: File): Pair<String, String>? {
        val root = gamedataRoot.absoluteFile.normalize().path + File.separator
        val p = f.absoluteFile.normalize().path
        if (!p.startsWith(root)) return null
        val parts = p.removePrefix(root).split(File.separatorChar)
        if (parts.size < 2) return null
        return parts[0] to parts.drop(1).joinToString("/")
    }

    private fun publicOf(g: GameRef, rel: String): String? {
        val name = nameOf(rel)
        if (name.startsWith(AtomicFiles.TEMP_PREFIX) || StoragePaths.isTemp(name)) return null
        return when {
            rel == "sav/game.sav" || rel == "sav/game.sav.size" -> StoragePaths.file(Kind.SAVES, g, name)
            rel.startsWith("states/") && rel.count { it == '/' } == 1 &&
                (name.endsWith("." + StateContainer.EXTENSION) || name == "order") -> StoragePaths.file(Kind.SAVE_STATES, g, name)
            rel == "resume/resume.${StateContainer.EXTENSION}" -> StoragePaths.file(Kind.SAVE_STATES, g, name)
            rel == "vault/meta.txt" -> StoragePaths.file(Kind.SAVE_STATES, g, VAULT_META)
            rel == "vault/history.txt" -> StoragePaths.file(Kind.SAVE_STATES, g, VAULT_HISTORY)
            rel.startsWith("backups/") && rel.count { it == '/' } == 1 && (name.endsWith(".sav") || name.endsWith(".sav.meta")) -> StoragePaths.file(Kind.SAVE_BACKUPS, g, name)
            rel == "cheats" -> StoragePaths.file(Kind.CHEATS, g, "cheats.txt")
            rel == "prefs" -> joinPath(Kind.SETTINGS.folder, "Games", StoragePaths.platformFolder(g.platform), StoragePaths.gameFolder(g), "prefs.txt")
            else -> null
        }
    }

    override fun publicPath(private: File): String? {
        val (cid, rel) = rel(private) ?: return null
        val g = games(cid) ?: return null
        return publicOf(g, rel)
    }

    /** All public paths of one game (existing private files only): migration and "clear saves". */
    fun allFor(contentId: String): List<Pair<File, String>> {
        val g = games(contentId) ?: return emptyList()
        val dir = File(gamedataRoot, contentId)
        return dir.walkTopDown().filter { it.isFile }.mapNotNull { f -> rel(f)?.second?.let { publicOf(g, it) }?.let { f to it } }.toList()
    }

    /** game.json for the public folder that holds [publicPath]; null for non-game paths. */
    fun gameInfoFor(publicPath: String, contentId: String): Pair<String, ByteArray>? {
        val g = games(contentId) ?: return null
        val dir = parentOf(publicPath)
        return joinPath(dir, StoragePaths.GAME_INFO) to StoragePaths.gameInfo(g).toByteArray(Charsets.UTF_8)
    }

    fun contentIdOf(private: File): String? = rel(private)?.first

    /** The game with its fixed folder name, or null when it is unknown. */
    fun publicPathRef(contentId: String): GameRef? = games(contentId)

    override fun privateFile(path: String): File? = privateOf(path)?.first

    /**
     * The content id whose per-game public folder holds [path] (folder registry, else the folder's id suffix), without
     * asking whether the game is still known — F-1 (D-111) needs it for games that no longer map (local-only demo cards).
     */
    fun contentIdOfPath(path: String): String? {
        val seg = path.split('/')
        val kind = Kind.entries.firstOrNull { it.folder == seg.firstOrNull() } ?: return null
        val settingsGame = kind == Kind.SETTINGS && seg.getOrNull(1) == "Games"
        if (!kind.perGame && !settingsGame) return null
        val folder = seg.getOrNull(if (settingsGame) 3 else 2) ?: return null
        return folders.contentIdOf(folder) ?: run {
            val id12 = folder.substringAfterLast('_', "").lowercase()
            if (id12.length != StoragePaths.ID_CHARS) return null
            gamedataRoot.listFiles()?.firstOrNull { it.isDirectory && it.name.lowercase().startsWith(id12) }?.name
        }
    }

    /** Reverse direction: the private file behind [path], and its game. */
    fun privateOf(path: String): Pair<File, String>? {
        val seg = path.split('/')
        val kind = Kind.entries.firstOrNull { it.folder == seg.firstOrNull() } ?: return null
        val settingsGame = kind == Kind.SETTINGS && seg.getOrNull(1) == "Games"
        val cid = contentIdOfPath(path) ?: return null
        val g = games(cid) ?: return null
        val rel = privateRel(kind, seg.last(), settingsGame) ?: return null
        val f = File(File(gamedataRoot, cid), rel)
        return if (publicOf(g, rel) == path) f to cid else null
    }

    override fun source(path: String): SyncSource? {
        if (nameOf(path) == StoragePaths.GAME_INFO) return mirror.source(path)
        val (f, cid) = privateOf(path) ?: return null
        return fileSource(f, checkFor(f, cid), if (f.name.endsWith(StateContainer.EXTENSION)) StateContainer.MAX_BYTES.toLong() else SavRules.MAX_SAV_BYTES + 1024)
    }

    fun checkFor(f: File, contentId: String): (ByteArray) -> String? = when {
        f.name.endsWith("." + StateContainer.EXTENSION) -> PublicChecks.state(contentId)
        f.name == "game.sav" || (f.parentFile?.name == "backups" && f.name.endsWith(".sav")) -> PublicChecks.sav
        else -> PublicChecks.text
    }
}

/**
 * Files GooseyArc generates for the public folder (README, game.json, layout / settings / library JSON) keep their
 * private authoritative copy in a mirror directory at the same relative path: write the mirror atomically, then
 * submit the path.
 */
class MirrorMapping(val dir: File, private val importers: (String) -> ((ByteArray) -> String?)? = { null }) : Mapping {
    fun fileFor(path: String): File = File(dir, path)

    /**
     * The per-game save folders hold save data mapped by [GameDataMapping]; the only generated file there is game.json.
     * Anything else in them is never claimed here (a save of an unknown game must not be taken for a generated file).
     */
    private fun covers(path: String): Boolean =
        path.substringBefore('/') !in SAVE_FOLDERS || path.substringAfterLast('/') == StoragePaths.GAME_INFO

    override fun privateFile(path: String): File? = if (covers(path)) fileFor(path) else null

    private companion object {
        val SAVE_FOLDERS = setOf(Kind.SAVES.folder, Kind.SAVE_STATES.folder, Kind.SAVE_BACKUPS.folder, Kind.CHEATS.folder)
    }

    /** Writes the mirror copy; returns true when it changed (callers then submit the path). */
    fun put(path: String, bytes: ByteArray): Boolean {
        val f = fileFor(path)
        if (f.isFile && f.readBytes().contentEquals(bytes)) return false
        AtomicFiles.write(f, bytes)
        return true
    }

    fun remove(path: String): Boolean = fileFor(path).delete()

    override fun publicPath(private: File): String? {
        val root = dir.absoluteFile.normalize().path + File.separator
        val p = private.absoluteFile.normalize().path
        return if (p.startsWith(root)) p.removePrefix(root).replace(File.separatorChar, '/') else null
    }

    override fun source(path: String): SyncSource? {
        if (!covers(path)) return null
        val f = fileFor(path)
        val imp = importers(path)
        return SyncSource(
            open = { openOrNull(f) },
            size = { if (f.isFile) f.length() else -1 },
            validate = PublicChecks.text,
            importer = imp?.let { apply -> { b: ByteArray -> apply(b)?.let { throw java.io.IOException(it) }; AtomicFiles.write(f, b) } },
            maxImportBytes = PublicChecks.TEXT_MAX,
        )
    }
}

/**
 * A private directory whose files appear one-to-one in a public folder (covers, background images).
 * [publicName] / [privateName] translate names (e.g. `bg-1.img` ↔ `bg-1.png` by the image signature).
 */
class DirMapping(
    val publicDir: String,
    val privateDir: File,
    private val accept: (File) -> Boolean,
    private val publicName: (File) -> String? = { it.name },
    private val privateName: (String) -> String? = { it },
    private val check: (ByteArray) -> String? = PublicChecks.image,
    private val maxImport: Long = 40L * 1024 * 1024,
) : Mapping {
    override fun publicPath(private: File): String? {
        if (private.parentFile?.absoluteFile?.normalize() != privateDir.absoluteFile.normalize() || !accept(private)) return null
        return publicName(private)?.let { joinPath(publicDir, it) }
    }

    override fun privateFile(path: String): File? =
        if (parentOf(path) != publicDir) null else privateName(nameOf(path))?.let { File(privateDir, it) }?.takeIf(accept)

    override fun source(path: String): SyncSource? {
        if (parentOf(path) != publicDir) return null
        val name = privateName(nameOf(path)) ?: return null
        val f = File(privateDir, name)
        if (!accept(f)) return null
        return fileSource(f, check, maxImport)
    }
}

/** First mapping that knows a path wins. */
class Mappings(val all: List<Mapping>) : Mapping {
    override fun publicPath(private: File): String? = all.firstNotNullOfOrNull { it.publicPath(private) }
    override fun source(path: String): SyncSource? = all.firstNotNullOfOrNull { it.source(path) }
    override fun privateFile(path: String): File? = all.firstNotNullOfOrNull { it.privateFile(path) }
}
