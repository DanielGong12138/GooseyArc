// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import xyz.goosegba.arc.core.model.Platform

/** Top-level folders of Download/GooseyArc (UNIFIED_STORAGE §2). Names are fixed English, never translated. */
enum class Kind(val folder: String, val perGame: Boolean) {
    ROMS("ROMs", false),
    SAVES("Saves", true),
    SAVE_STATES("SaveStates", true),
    SAVE_BACKUPS("SaveBackups", true),
    SCREENSHOTS("Screenshots", true),
    RECORDINGS("Recordings", true),
    LAYOUTS("Layouts", false),
    BACKGROUNDS("Backgrounds", false),
    COVERS("Covers", false),
    CHEATS("Cheats", true),
    CONTROLLERS("Controllers", false),
    DEX("Dex", false),
    NOTES("Notes", true),
    PLAY_HISTORY("PlayHistory", false),
    COLLECTIONS("Collections", false),
    SETTINGS("Settings", false),
    BACKUPS("Backups", false),
    EXPORTS("Exports", false),
}

/**
 * Which copy of GooseyArc owns the folder (UNIFIED_STORAGE §8, X-STORE-12): the release app uses the
 * GooseyArc folder itself, debug / internal builds `_Dev`, automated tests `_Dev/_Test/<run>`. They never
 * share writable saves.
 */
sealed class Channel(val subPath: String) {
    data object Release : Channel("")
    data object Dev : Channel("_Dev")
    data class Candidate(val profile: String) : Channel("_Dev/Candidates/$profile") {
        init { require(profile in setOf("mgba", "melonds", "dual")) }
    }
    data class Test(val run: String) : Channel("_Dev/_Test/" + StoragePaths.safeName(run, 40))

    /** Path below Download/ of this channel's root, e.g. "GooseyArc/_Dev". */
    val downloadPath: String get() = joinPath(StoragePaths.ROOT, subPath)
}

/** Facts about one game the paths need. [coreTestOnly] = MockCore and other development cores (kept apart). */
data class GameRef(
    val contentId: String,
    val title: String,
    val platform: Platform,
    val coreId: String = "",
    val coreTestOnly: Boolean = false,
    /** Folder name fixed when the game's folders were first created (renaming the game never moves them). */
    val folder: String? = null,
)

/** The only place that builds public paths (UNIFIED_STORAGE §4 "唯一的路径生成处"). */
object StoragePaths {
    const val ROOT = "GooseyArc"
    const val README = "README.txt"
    const val GAME_INFO = "game.json"
    const val ID_CHARS = 12
    const val NAME_CHARS = 40
    const val PART = ".part"
    const val BAK = ".bak"

    private val illegal = Regex("""[\\/:*?"<>|\u0000-\u001f\u007f]""")

    /** Safe file-name part: illegal characters become '_', trimmed, at most [max] characters, never empty. */
    fun safeName(raw: String, max: Int = NAME_CHARS): String {
        val s = raw.replace(illegal, "_").trim().trim('.').replace(Regex("\\s+"), " ")
        val cut = if (s.codePointCount(0, s.length) > max) s.substring(0, s.offsetByCodePoints(0, max)).trimEnd() else s
        return cut.ifEmpty { "game" }
    }

    fun platformFolder(p: Platform): String = p.filterGroup.shortName

    /** "<名称>_<id>": the folder name is fixed when first created; the id keeps two games with one title apart. */
    fun gameFolder(g: GameRef): String = g.folder ?: (safeName(g.title) + "_" + g.contentId.take(ID_CHARS).lowercase())

    /**
     * `<Kind>/<平台>/<名称>_<id>`; data of a development core (MockCore) goes one level deeper into
     * `core-<id>/`, so it can never be read as a real core's save (X-STORE-12).
     */
    fun gameDir(kind: Kind, g: GameRef): String {
        require(kind.perGame) { "$kind is not per game" }
        val base = joinPath(kind.folder, platformFolder(g.platform), gameFolder(g))
        return if (g.coreTestOnly && kind in coreSeparated) joinPath(base, "core-" + safeName(g.coreId.ifEmpty { "test" }, 20)) else base
    }

    private val coreSeparated = setOf(Kind.SAVES, Kind.SAVE_STATES, Kind.SAVE_BACKUPS)

    fun file(kind: Kind, g: GameRef, name: String): String = joinPath(gameDir(kind, g), name)

    /** "<名称>_<yyyyMMdd_HHmmss>.png" (X-STORE-05). */
    fun mediaName(g: GameRef, stamp: String, ext: String): String = safeName(g.title) + "_" + stamp + "." + ext

    fun isTemp(name: String) = name.endsWith(PART) || name.endsWith(BAK)

    /** Contents of game.json: lets recovery map a folder back to its game (the folder name may be outdated). */
    fun gameInfo(g: GameRef): String =
        "{\"format\":\"gooseyarc-game\",\"version\":1,\"contentId\":\"${g.contentId}\",\"platform\":\"${g.platform.name}\",\"title\":${Json.quote(g.title)}" +
            (if (g.coreTestOnly) ",\"core\":\"${g.coreId}\"" else "") + "}"

    val README_TEXT: String = """
GooseyArc
=========

本文件夹保存 GooseyArc 的玩家数据。卸载 GooseyArc 不会删除这里的文件。
This folder holds your GooseyArc data. Uninstalling GooseyArc does not delete it.

ROMs/          你自己的游戏文件（复制导入时的推荐位置） / your own game files
Saves/         游戏内存档 / in-game saves
SaveStates/    即时存档、缩略图与继续点 / save states, thumbnails, continue points
SaveBackups/   存档的多代自动备份 / automatic save backups
Screenshots/   截图 / screenshots
Recordings/    录像 / recordings
Layouts/       横竖屏按键布局 / on-screen key layouts
Backgrounds/   自定义背景 / custom backgrounds
Covers/        卡带封面 / cartridge covers
Cheats/        金手指 / cheats
Controllers/   手柄映射 / controller mapping
Dex/           自建图鉴资料包 / your own dex packs
Notes/         游戏笔记 / game notes
PlayHistory/   游戏记录 / play history
Collections/   游戏库与收藏 / library and collections
Settings/      可迁移设置 / portable settings
Backups/       完整个人数据备份 / full personal backups
Exports/       其他导出 / other exports

数据保护 / Data protection
- 存档先在应用内部安全写入，再复制到这里；这里的副本被修改时，GooseyArc 不会自动覆盖，而是让你选择保留哪一份。
  Saves are written safely inside the app first and then copied here. If you change a copy here, GooseyArc
  never overwrites it silently; it asks which one to keep.
- 系统清理工具、手动删除或恢复出厂设置删除的文件无法找回。请定期备份本文件夹。
  Files removed by cleaning tools, by hand or by a factory reset cannot be recovered. Back up this folder.
- 不要在这里放可执行文件；GooseyArc 从不执行本文件夹中的任何程序。
  GooseyArc never runs any program from this folder.
""".trimStart()
}

/** Tiny JSON helpers for the few records this module writes (no JSON library in a JVM module). */
object Json {
    fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    /** Reads a top-level string field of a flat JSON object (enough for game.json). */
    fun field(json: String, name: String): String? {
        val m = Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json) ?: return null
        return unescape(m.groupValues[1])
    }

    private fun unescape(v: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) {
                when (val n = v[i + 1]) {
                    'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t')
                    'u' -> if (i + 5 < v.length) { sb.append(v.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                    else -> sb.append(n)
                }
                i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }
}
