// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import xyz.goosegba.arc.core.gamedata.BackupHealth
import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.KeyValue
import xyz.goosegba.arc.core.gamedata.StateDecode
import xyz.goosegba.arc.core.gamedata.StateHeader
import xyz.goosegba.arc.core.gamedata.VaultCheckStatus
import xyz.goosegba.arc.core.gamedata.VaultStore
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.PublicTree
import xyz.goosegba.arc.core.storage.SafeWrite
import xyz.goosegba.arc.core.storage.StorageCore
import xyz.goosegba.arc.core.storage.TreeEntry
import java.io.File
import java.security.MessageDigest

// ---- space (E2-E) ----------------------------------------------------------------------------------------------

/** What the space page groups files by. Every file belongs to exactly one group, so nothing is counted twice. */
enum class SpaceGroup {
    SAV, STATES, RESUME, RESERVE, SAV_BACKUPS, VAULT, FULL_BACKUPS, SETTINGS, LAYOUTS, COVERS, BACKGROUNDS,
    SCREENSHOTS, RECORDINGS, NOTES, LIBRARY, ROMS, APP_DATA, TEMP, TEST_DATA, OTHER,
}

/** Bytes and files of one group inside the app (private) and in the public folder, counted separately. */
data class SpaceLine(val group: SpaceGroup, val privateBytes: Long, val privateFiles: Int, val publicBytes: Long, val publicFiles: Int) {
    val totalBytes: Long get() = privateBytes + publicBytes
}

data class SpaceReport(
    val lines: List<SpaceLine>,
    /** False when the public folder is not granted: public usage could not be counted (never guessed). */
    val publicCounted: Boolean,
    val privateFree: Long?,
    val publicFree: Long?,
) {
    val privateTotal: Long get() = lines.sumOf { it.privateBytes }
    val publicTotal: Long get() = lines.sumOf { it.publicBytes }
    fun line(g: SpaceGroup) = lines.firstOrNull { it.group == g }
}

object Space {
    /**
     * Group of a private file. [root] is the name of the app folder it was found in ("files", "cache", "databases",
     * "shared_prefs", "no_backup"), [rel] its path below that folder with "/".
     */
    fun privateGroup(root: String, rel: String): SpaceGroup {
        if (root == "cache" || root == "code_cache") return SpaceGroup.TEMP
        if (root != "files") return SpaceGroup.APP_DATA
        val p = rel.split('/')
        return when (p[0]) {
            "gamedata" -> when {
                p.size == 3 && (p[2] == "cheats" || p[2] == "prefs") -> SpaceGroup.SETTINGS
                p.size < 4 -> SpaceGroup.OTHER
                p[2] == "sav" -> SpaceGroup.SAV
                p[2] == "states" -> if (p.last().startsWith(".reserve-")) SpaceGroup.RESERVE else SpaceGroup.STATES
                p[2] == "resume" || p[2] == "protect" -> SpaceGroup.RESUME
                p[2] == "backups" -> SpaceGroup.SAV_BACKUPS
                p[2] == "vault" -> SpaceGroup.VAULT
                else -> SpaceGroup.OTHER
            }
            "backups" -> SpaceGroup.FULL_BACKUPS
            "vault" -> SpaceGroup.VAULT
            "backup-work", "restore-staging", "restore-tx" -> SpaceGroup.TEMP
            "covers" -> SpaceGroup.COVERS
            "backgrounds" -> SpaceGroup.BACKGROUNDS
            "screenshots" -> SpaceGroup.SCREENSHOTS
            "recordings" -> SpaceGroup.RECORDINGS
            "layouts" -> SpaceGroup.LAYOUTS
            "roms" -> SpaceGroup.ROMS
            else -> SpaceGroup.APP_DATA
        }
    }

    /** Group of a public file (path below the channel's GooseyArc folder). */
    fun publicGroup(path: String): SpaceGroup {
        val p = path.split('/')
        val name = p.last()
        return when (p[0]) {
            "_Test" -> SpaceGroup.TEST_DATA
            // identity record of a game folder (recovery), not save data
            else -> if (name == "game.json") SpaceGroup.APP_DATA else null
        } ?: when (p[0]) {
            "ROMs" -> SpaceGroup.ROMS
            "Saves" -> SpaceGroup.SAV
            "SaveStates" -> when {
                name == xyz.goosegba.arc.core.storage.VAULT_META || name == xyz.goosegba.arc.core.storage.VAULT_HISTORY -> SpaceGroup.VAULT
                name.startsWith("resume.") -> SpaceGroup.RESUME
                else -> SpaceGroup.STATES
            }
            "SaveBackups" -> SpaceGroup.SAV_BACKUPS
            "Screenshots" -> SpaceGroup.SCREENSHOTS
            "Recordings" -> SpaceGroup.RECORDINGS
            "Layouts" -> SpaceGroup.LAYOUTS
            "Backgrounds" -> SpaceGroup.BACKGROUNDS
            "Covers" -> SpaceGroup.COVERS
            "Cheats", "Settings", "Controllers" -> SpaceGroup.SETTINGS
            "Notes" -> SpaceGroup.NOTES
            "PlayHistory", "Collections", "Dex" -> SpaceGroup.LIBRARY
            "Backups" -> SpaceGroup.FULL_BACKUPS
            else -> SpaceGroup.OTHER
        }
    }

    /**
     * Counts [privateRoots] (name → folder) and, when [tree] is given, the public folder. Files are visited once each;
     * folders reached through a link outside the root are not entered.
     */
    fun measure(privateRoots: Map<String, File>, tree: PublicTree?, privateFree: Long? = null): SpaceReport {
        val priv = HashMap<SpaceGroup, LongArray>()
        val pub = HashMap<SpaceGroup, LongArray>()
        for ((name, root) in privateRoots) {
            val base = root.canonicalFile
            base.walkTopDown().onEnter { d -> d == base || d.canonicalFile.path.startsWith(base.path + File.separator) }.filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(base).invariantSeparatorsPath // base: walked paths are canonical (/data/user/0 → /data/data)
                val g = privateGroup(name, rel)
                priv.getOrPut(g) { LongArray(2) }.let { it[0] += f.length(); it[1]++ }
            }
        }
        var counted = false
        if (tree != null) {
            counted = runCatching {
                walk(tree, "") { path, e -> pub.getOrPut(publicGroup(path)) { LongArray(2) }.let { it[0] += e.size; it[1]++ } }
                true
            }.getOrDefault(false)
            if (!counted) pub.clear()
        }
        val lines = SpaceGroup.entries.mapNotNull { g ->
            val a = priv[g]; val b = pub[g]
            if (a == null && b == null) null else SpaceLine(g, a?.get(0) ?: 0, (a?.get(1) ?: 0).toInt(), b?.get(0) ?: 0, (b?.get(1) ?: 0).toInt())
        }
        return SpaceReport(lines, counted, privateFree, if (counted) runCatching { tree?.freeBytes() }.getOrNull() else null)
    }

    private fun walk(tree: PublicTree, dir: String, each: (String, TreeEntry) -> Unit) {
        for (e in tree.list(dir).orEmpty()) {
            val path = if (dir.isEmpty()) e.name else "$dir/${e.name}"
            if (e.isDir) walk(tree, path, each) else each(path, e)
        }
    }
}

// ---- integrity (E2-E) ------------------------------------------------------------------------------------------

enum class HealthStatus { OK, WARN, ERROR, UNVERIFIED }

enum class HealthKind { SAV, STATE, RESUME, SAV_BACKUP, VAULT, PUBLIC_COPY, FULL_BACKUP }

enum class HealthReason {
    OK,
    /** A save size different from what the core reported last time. */
    SIZE_MISMATCH,
    /** Not a valid file: checksum, truncation, header (save state / continue point). */
    DAMAGED,
    /** The save state names another game. */
    OTHER_GAME,
    /** Main file damaged, the last good copy is used. */
    FALLBACK_USED,
    /** Made by the test core: never verified with a real core ("尚未验证"). */
    TEST_CORE,
    /** No core of this platform has run on this device yet: compatibility not verified. */
    NO_CORE_HERE,
    /** Made by another core or core version than the one here. */
    OTHER_CORE,
    /** SAV backup checksum does not match its description. */
    CORRUPT,
    /** SAV backup description lost: content unverified. */
    UNVERIFIED_BACKUP,
    /** Vault file has lines this version cannot read. */
    BAD_META,
    /** Locked save changed / missing since it was locked. */
    LOCK_CHANGED, LOCK_MISSING,
    /** Public recovery copy missing or different from the data in the app. */
    PUBLIC_MISSING, PUBLIC_DIFFERS,
    /** Public folder not granted: recovery copies could not be checked. */
    NOT_GRANTED,
    /** A full backup failed its complete check. */
    BAD_BACKUP,
}

data class HealthItem(val contentId: String?, val kind: HealthKind, val name: String, val status: HealthStatus, val reason: HealthReason, val detail: String = "")

/**
 * Integrity check of everything a game owns (E2-E): existence, length, SHA-256, content id, core, SAV backups, vault
 * metadata and locks, and the public recovery copies. Read only: nothing is repaired or changed.
 */
class IntegrityChecker(
    private val gamedataRoot: File,
    private val core: StorageCore,
    private val tree: PublicTree?,
    private val currentCore: (Platform) -> CoreStamp?,
) {
    fun gameIds(): List<String> = gamedataRoot.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(Regex("[0-9a-zA-Z-]{8,128}")) }.map { it.name }.sorted()

    fun checkAll(): List<HealthItem> {
        val out = ArrayList<HealthItem>()
        if (tree == null) out += HealthItem(null, HealthKind.PUBLIC_COPY, "", HealthStatus.WARN, HealthReason.NOT_GRANTED)
        for (id in gameIds()) out += checkGame(id)
        return out
    }

    private fun sha(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
        f.inputStream().use { s -> val b = ByteArray(256 * 1024); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        SafeWrite.hex(md.digest())
    }

    private fun coreStatus(h: StateHeader): Pair<HealthStatus, HealthReason> {
        if (h.core.isTestCore) return HealthStatus.UNVERIFIED to HealthReason.TEST_CORE
        val cur = currentCore(h.platform) ?: return HealthStatus.UNVERIFIED to HealthReason.NO_CORE_HERE
        return if (cur.id != h.core.id || cur.version != h.core.version || cur.abi != h.core.abi || cur.isTestCore) HealthStatus.WARN to HealthReason.OTHER_CORE
        else HealthStatus.OK to HealthReason.OK
    }

    /** The public copy of the private file [f]: present and identical? */
    private fun publicCopy(cid: String, f: File, out: MutableList<HealthItem>) {
        val t = tree ?: return
        val path = core.mappings.publicPath(f) ?: return
        val h = runCatching { SafeWrite.hashOf(t, path) }.getOrNull()
        out += when {
            h == null -> HealthItem(cid, HealthKind.PUBLIC_COPY, path, HealthStatus.WARN, HealthReason.PUBLIC_MISSING)
            h.sha != sha(f) || h.size != f.length() -> HealthItem(cid, HealthKind.PUBLIC_COPY, path, HealthStatus.WARN, HealthReason.PUBLIC_DIFFERS)
            else -> HealthItem(cid, HealthKind.PUBLIC_COPY, path, HealthStatus.OK, HealthReason.OK)
        }
    }

    fun checkGame(cid: String): List<HealthItem> {
        val s = GameDataStore(gamedataRoot, cid)
        val out = ArrayList<HealthItem>()
        // in-game save
        if (s.sav.exists()) {
            val size = s.sav.size() ?: 0
            val reported = s.sav.reportedSize()
            out += if (reported != null && reported.toLong() != size) HealthItem(cid, HealthKind.SAV, "game.sav", HealthStatus.WARN, HealthReason.SIZE_MISMATCH, "$size / $reported")
            else HealthItem(cid, HealthKind.SAV, "game.sav", HealthStatus.OK, HealthReason.OK, size.toString())
            publicCopy(cid, s.sav.file, out)
        }
        // save states
        for (i in s.slots.list()) {
            val name = "slot-${i.slot}"
            val h = i.state
            if (h == null) {
                if (i.problem != null) out += HealthItem(cid, HealthKind.STATE, name, HealthStatus.ERROR, HealthReason.DAMAGED, i.problem!!.name)
                continue
            }
            out += when {
                h.contentId != cid -> HealthItem(cid, HealthKind.STATE, name, HealthStatus.ERROR, HealthReason.OTHER_GAME)
                i.usedPrevious -> HealthItem(cid, HealthKind.STATE, name, HealthStatus.WARN, HealthReason.FALLBACK_USED)
                else -> coreStatus(h).let { (st, r) -> HealthItem(cid, HealthKind.STATE, name, st, r, "${h.core.name.ifEmpty { h.core.id }} ${h.core.version}") }
            }
            val main = File(s.dir, "states/slot-${i.slot}.${xyz.goosegba.arc.core.gamedata.StateContainer.EXTENSION}")
            if (main.isFile && !i.usedPrevious) publicCopy(cid, main, out)
        }
        // continue point
        when (val r = s.resume.read()) {
            null -> Unit
            is StateDecode.Invalid -> out += HealthItem(cid, HealthKind.RESUME, "resume", HealthStatus.ERROR, HealthReason.DAMAGED, r.problem.name)
            is StateDecode.Ok -> {
                val h = r.file.header
                out += if (h.contentId != cid) HealthItem(cid, HealthKind.RESUME, "resume", HealthStatus.ERROR, HealthReason.OTHER_GAME)
                else coreStatus(h).let { (st, re) -> HealthItem(cid, HealthKind.RESUME, "resume", st, re) }
                publicCopy(cid, s.resume.file, out)
            }
        }
        // SAV backups
        for (b in s.backups.list()) {
            out += when (b.health) {
                BackupHealth.OK -> HealthItem(cid, HealthKind.SAV_BACKUP, b.file.name, HealthStatus.OK, HealthReason.OK)
                BackupHealth.CORRUPT -> HealthItem(cid, HealthKind.SAV_BACKUP, b.file.name, HealthStatus.ERROR, HealthReason.CORRUPT)
                BackupHealth.UNVERIFIED -> HealthItem(cid, HealthKind.SAV_BACKUP, b.file.name, HealthStatus.WARN, HealthReason.UNVERIFIED_BACKUP)
            }
            publicCopy(cid, b.file, out)
        }
        // vault metadata and locks
        val meta = s.vault.metaFile
        if (meta.isFile) {
            val raw = runCatching { KeyValue.decode(meta.readBytes()) }.getOrNull()
            val bad = raw?.keys?.count { k -> '|' !in k || !VaultStore.ID.matches(k.substringBeforeLast('|')) } ?: 1
            out += if (bad > 0) HealthItem(cid, HealthKind.VAULT, "vault-meta.txt", HealthStatus.WARN, HealthReason.BAD_META, bad.toString())
            else HealthItem(cid, HealthKind.VAULT, "vault-meta.txt", HealthStatus.OK, HealthReason.OK)
            publicCopy(cid, meta, out)
        }
        for (c in s.checkLocked()) {
            if (c.status == VaultCheckStatus.OK) continue
            out += HealthItem(cid, HealthKind.VAULT, c.entry.name ?: c.entry.id, HealthStatus.ERROR,
                if (c.status == VaultCheckStatus.MISSING) HealthReason.LOCK_MISSING else HealthReason.LOCK_CHANGED, c.status.name)
        }
        return out
    }

    companion object {
        /** Worst first, then by game and name: what the page lists on top. */
        val order = compareBy<HealthItem>({ listOf(HealthStatus.ERROR, HealthStatus.WARN, HealthStatus.UNVERIFIED, HealthStatus.OK).indexOf(it.status) }, { it.contentId ?: "" }, { it.kind }, { it.name })
    }
}
