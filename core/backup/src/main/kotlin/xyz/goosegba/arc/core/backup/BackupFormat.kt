// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import xyz.goosegba.arc.core.gamedata.SavRules
import xyz.goosegba.arc.core.gamedata.StateContainer

/**
 * What the player can choose to back up (owner instruction E2-A). [internal] categories travel with others and are
 * never offered on their own: game.json identifies a game folder; the save vault files (names, tags, notes, locks,
 * history) go with save states or SAV backups.
 */
enum class Category(val internal: Boolean = false) {
    GAME_SAV, SAVE_STATES, SAV_BACKUPS, RESUME, CHEATS,
    LIBRARY, FAVORITES, ALBUMS, NOTES, PLAY_HISTORY,
    SCREENSHOTS, LAYOUTS, BACKGROUNDS, COVERS, CONTROLLERS, SETTINGS, DEX_PACKS, DELETIONS,
    GAME_INFO(internal = true), VAULT(internal = true);

    companion object {
        val selectable: List<Category> = entries.filter { !it.internal }
    }
}

/**
 * The `.gabackup` container, format version 1 (see docs/expansion/BACKUP_FORMAT.md):
 *
 *     data/<public path>    every file at exactly the path it has in Download/GooseyArc (UNIFIED_STORAGE), so the same
 *                           mapping and the same checks serve sync, recovery and backups
 *     manifest.json         written LAST: format, version, app, time, categories, games, every file with size and SHA-256
 *
 * Never inside: ROMs, BIOS, firmware, emulator cores, native libraries, keys, certificates, logs, exports, recordings
 * or other backups. A path that does not belong to a known category is refused, both when writing and when reading.
 */
object BackupFormat {
    const val FORMAT = "gooseyarc-backup"
    const val VERSION = 1
    const val EXTENSION = "gabackup"
    const val MANIFEST = "manifest.json"
    const val DATA = "data/"
    const val FOLDER = "Backups"

    private const val TEXT_MAX = 8L * 1024 * 1024
    private const val IMAGE_MAX = 40L * 1024 * 1024
    private val SAV_MAX = SavRules.MAX_SAV_BYTES.toLong() + 1024

    /** Category of a data path (relative to `data/`), or null when such a file may not be in a backup. */
    fun classify(path: String): Category? {
        if (!PathRules.safe(path)) return null
        val seg = path.split('/')
        val name = seg.last()
        // data of a development core sits one level deeper (StoragePaths.gameDir: `core-<id>/`)
        val gameDepth = seg.size == 4 || (seg.size == 5 && seg[3].startsWith("core-"))
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (seg[0]) {
            "Saves" -> when {
                !gameDepth -> null
                name == "game.json" -> Category.GAME_INFO
                name == "game.sav" || name == "game.sav.size" -> Category.GAME_SAV
                else -> null
            }
            "SaveStates" -> when {
                !gameDepth -> null
                name == "game.json" -> Category.GAME_INFO
                name == "resume." + StateContainer.EXTENSION -> Category.RESUME
                name == "order" || (name.startsWith("slot-") && name.endsWith("." + StateContainer.EXTENSION)) -> Category.SAVE_STATES
                name == VAULT_META || name == VAULT_HISTORY -> Category.VAULT
                else -> null
            }
            "SaveBackups" -> when {
                !gameDepth -> null
                name == "game.json" -> Category.GAME_INFO
                name.startsWith("b-") && (name.endsWith(".sav") || name.endsWith(".sav.meta")) -> Category.SAV_BACKUPS
                else -> null
            }
            "Cheats" -> when {
                seg.size != 4 -> null
                name == "game.json" -> Category.GAME_INFO
                name == "cheats.txt" -> Category.CHEATS
                else -> null
            }
            "Settings" -> when {
                path == "Settings/settings.json" -> Category.SETTINGS
                path == "Settings/deletions.json" -> Category.DELETIONS
                seg.size == 5 && seg[1] == "Games" && name == "prefs.txt" -> Category.SETTINGS
                seg.size == 5 && seg[1] == "Games" && name == "game.json" -> Category.GAME_INFO
                else -> null
            }
            "Controllers" -> if (path == "Controllers/controllers.json") Category.CONTROLLERS else null
            "Collections" -> when (path) {
                "Collections/library.json" -> Category.LIBRARY
                "Collections/albums.json" -> Category.ALBUMS
                else -> null
            }
            "Notes" -> if (name == "notes.json" && seg.size in 3..4) Category.NOTES else null
            "PlayHistory" -> if (path == "PlayHistory/play-history.json") Category.PLAY_HISTORY else null
            "Screenshots" -> if (seg.size == 4 && ext == "png") Category.SCREENSHOTS else null
            "Layouts" -> if (seg.size == 2 && ext == "json") Category.LAYOUTS else null
            "Backgrounds" -> if (seg.size == 2 && (ext in setOf("png", "jpg", "webp") || name == "backgrounds.json")) Category.BACKGROUNDS else null
            "Covers" -> if (seg.size == 2 && ext == "png") Category.COVERS else null
            "Dex" -> if (seg.size in 2..3 && ext == "json") Category.DEX_PACKS else null
            else -> null
        }
    }

    /** Largest file of a category the reader accepts. */
    fun maxBytes(c: Category): Long = when (c) {
        Category.GAME_SAV, Category.SAV_BACKUPS -> SAV_MAX
        Category.SAVE_STATES, Category.RESUME -> StateContainer.MAX_BYTES
        Category.SCREENSHOTS, Category.BACKGROUNDS, Category.COVERS -> IMAGE_MAX
        else -> TEXT_MAX
    }

    /** Categories whose files are written by the backup, given the player's choice. */
    fun expand(chosen: Set<Category>): Set<Category> {
        val s = chosen.toMutableSet()
        if (s.any { it in setOf(Category.GAME_SAV, Category.SAVE_STATES, Category.SAV_BACKUPS, Category.RESUME, Category.CHEATS) }) s += Category.GAME_INFO
        if (Category.SAVE_STATES in s || Category.SAV_BACKUPS in s) s += Category.VAULT
        if (Category.FAVORITES in s) s += Category.LIBRARY // favourites live in the library index; restore applies only what was chosen
        return s
    }

    const val VAULT_META = "vault-meta.txt"
    const val VAULT_HISTORY = "vault-history.txt"

    fun fileName(stamp: String, label: String = "GooseyArc-Backup") = "${label}_$stamp.$EXTENSION"
}

/** Path rules for names inside a backup (and nowhere else): relative, no traversal, no drive, no control characters. */
object PathRules {
    const val MAX_PATH = 400
    const val MAX_SEGMENT = 160
    private val BAD = setOf(':', '*', '?', '"', '<', '>', '|', '\\')

    fun safe(path: String): Boolean {
        if (path.isEmpty() || path.length > MAX_PATH) return false
        if (path.startsWith("/") || path.endsWith("/")) return false
        if (path.any { it < ' ' || it in BAD || it == '\u007f' }) return false
        val seg = path.split('/')
        return seg.all { s -> s.isNotEmpty() && s != "." && s != ".." && s.length <= MAX_SEGMENT && !s.endsWith(" ") && !s.endsWith(".") }
    }
}

data class AppInfo(val id: String, val versionName: String, val versionCode: Long, val channel: String)

/** One game that has data in the backup: enough to name its folders and check its save states on another device. */
data class GameEntry(val contentId: String, val title: String, val platform: String, val folder: String, val coreId: String, val coreVersion: String?, val testCore: Boolean)

data class ManifestFile(val path: String, val category: Category, val size: Long, val sha256: String, val contentId: String?, val extra: Map<String, String> = emptyMap())

data class Manifest(
    val formatVersion: Int,
    val createdAt: Long,
    val app: AppInfo,
    val categories: Set<Category>,
    val games: List<GameEntry>,
    val files: List<ManifestFile>,
    val notes: List<String> = emptyList(),
) {
    val totalBytes: Long get() = files.sumOf { it.size }

    fun toJson(): String = MiniJson.write(linkedMapOf(
        "format" to BackupFormat.FORMAT,
        "formatVersion" to formatVersion,
        "createdAt" to createdAt,
        "createdAtUtc" to java.time.Instant.ofEpochMilli(createdAt).toString(),
        "app" to linkedMapOf("id" to app.id, "versionName" to app.versionName, "versionCode" to app.versionCode, "channel" to app.channel),
        "categories" to categories.map { it.name }.sorted(),
        "games" to games.map { g -> linkedMapOf("contentId" to g.contentId, "title" to g.title, "platform" to g.platform, "folder" to g.folder, "coreId" to g.coreId, "coreVersion" to g.coreVersion, "testCore" to g.testCore) },
        "files" to files.map { f -> linkedMapOf<String, Any?>("path" to f.path, "category" to f.category.name, "size" to f.size, "sha256" to f.sha256, "contentId" to f.contentId).apply { if (f.extra.isNotEmpty()) put("extra", f.extra.toSortedMap()) } },
        "fileCount" to files.size,
        "totalBytes" to totalBytes,
        "notes" to notes,
        "excluded" to listOf("ROMs", "BIOS", "firmware", "emulator cores", "native libraries", "keys", "certificates", "logs", "exports", "recordings", "other backups"),
    ))

    companion object {
        /** Parses and checks a manifest; throws [BackupException] with the reason when it is not usable. */
        fun parse(text: String): Manifest {
            val o = try { MiniJson.parse(text) } catch (e: MiniJson.ParseException) { throw BackupException(BackupProblem.CORRUPT, "manifest: ${e.message}") } as? Map<*, *>
                ?: throw BackupException(BackupProblem.CORRUPT, "manifest is not an object")
            if (o.str("format") != BackupFormat.FORMAT) throw BackupException(BackupProblem.NOT_A_BACKUP, "format ${o.str("format")}")
            val v = o.long("formatVersion")?.toInt() ?: throw BackupException(BackupProblem.CORRUPT, "no formatVersion")
            if (v > BackupFormat.VERSION || v < 1) throw BackupException(BackupProblem.UNSUPPORTED_VERSION, "format version $v")
            val a = o["app"] as? Map<*, *> ?: emptyMap<String, Any?>()
            val cats = o.list("categories").orEmpty().mapNotNull { c -> Category.entries.firstOrNull { it.name == c } }.toSet()
            val games = o.list("games").orEmpty().mapNotNull { it as? Map<*, *> }.map { g ->
                GameEntry(g.str("contentId") ?: "", g.str("title") ?: "", g.str("platform") ?: "", g.str("folder") ?: "", g.str("coreId") ?: "", g.str("coreVersion"), g.bool("testCore") ?: false)
            }
            val files = o.list("files").orEmpty().map { x ->
                val f = x as? Map<*, *> ?: throw BackupException(BackupProblem.CORRUPT, "bad file entry")
                val path = f.str("path") ?: throw BackupException(BackupProblem.CORRUPT, "file without path")
                val cat = Category.entries.firstOrNull { it.name == f.str("category") } ?: throw BackupException(BackupProblem.CORRUPT, "unknown category for $path")
                val sha = f.str("sha256")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: throw BackupException(BackupProblem.CORRUPT, "bad checksum for $path")
                @Suppress("UNCHECKED_CAST")
                val extra = (f["extra"] as? Map<String, Any?>)?.mapValues { it.value?.toString() ?: "" }.orEmpty()
                ManifestFile(path, cat, f.long("size") ?: -1, sha, f.str("contentId"), extra)
            }
            return Manifest(v, o.long("createdAt") ?: 0, AppInfo(a.str("id") ?: "", a.str("versionName") ?: "", a.long("versionCode") ?: 0, a.str("channel") ?: ""), cats, games, files, o.list("notes").orEmpty().mapNotNull { it as? String })
        }
    }
}

/** Why a backup cannot be used. */
enum class BackupProblem {
    NOT_A_BACKUP, CORRUPT, UNSUPPORTED_VERSION, UNSAFE_PATH, DUPLICATE_ENTRY, NOT_ALLOWED_FILE, TOO_LARGE, SUSPICIOUS_COMPRESSION,
    TOO_MANY_FILES, MISMATCH, NO_SPACE, IO,
}

class BackupException(val problem: BackupProblem, message: String) : Exception(message)
