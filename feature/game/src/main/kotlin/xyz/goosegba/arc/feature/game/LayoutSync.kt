// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.flow.first
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.storage.ConflictKind
import xyz.goosegba.arc.core.storage.Kind
import xyz.goosegba.arc.core.storage.RestoreReport
import xyz.goosegba.arc.core.storage.joinPath

/**
 * E0-S (X-STORE-07): saved layouts appear in `Layouts/` as LayoutFile format 2 (the same file "导出" writes), one per
 * family and orientation (`GBA-land.json`) and per NDS portrait preset (`NDS-port-<preset>.json`). Internally they stay
 * in DataStore; recovery brings missing ones back after LayoutFile checks and never replaces a different local layout.
 */
object LayoutSync {
    internal data class Slot(val family: LayoutFamily, val landscape: Boolean, val preset: NdsLayoutKind?, val variant: LayoutVariant = LayoutVariant.STANDARD)

    /**
     * "layout_<family>_<land|port>[_<NDS preset>][_<LEFT|RIGHT|MIRROR>]". Preset names contain "_" themselves
     * (PORTRAIT_BALANCED), so the tail is matched as a whole: before E3-F it was split at every "_", which left the NDS
     * portrait preset layouts out of Layouts/ and the full backup (fixed here, D-094).
     */
    internal fun slotOf(key: String): Slot? {
        if (!key.startsWith("layout_")) return null
        val p = key.removePrefix("layout_").split('_', limit = 3)
        val f = LayoutFamily.entries.firstOrNull { it.name == p[0] } ?: return null
        val land = when (p.getOrNull(1)) { "land" -> true; "port" -> false; else -> return null }
        var rest = p.getOrNull(2)
        var variant = LayoutVariant.STANDARD
        if (rest != null) {
            LayoutVariant.entries.firstOrNull { it != LayoutVariant.STANDARD && (rest == it.name || rest!!.endsWith("_" + it.name)) }?.let { v ->
                variant = v; rest = rest!!.removeSuffix(v.name).removeSuffix("_").ifEmpty { null }
            }
        }
        val preset = rest?.let { k -> NdsLayoutKind.entries.firstOrNull { it.name == k } ?: return null }
        if (preset != null && (f != LayoutFamily.NDS || land)) return null
        return Slot(f, land, preset, variant)
    }

    fun pathOf(key: String): String? {
        val s = slotOf(key) ?: return null
        val name = "${s.family.name}-${if (s.landscape) "land" else "port"}" + (s.preset?.let { "-${it.name}" } ?: "") +
            (if (s.variant == LayoutVariant.STANDARD) "" else "-" + s.variant.name) + ".json"
        return joinPath(Kind.LAYOUTS.folder, name)
    }

    internal fun keyOf(fileName: String): String? {
        val base = fileName.removeSuffix(".json").takeIf { fileName.endsWith(".json") } ?: return null
        val key = "layout_" + base.replace('-', '_')
        return key.takeIf { pathOf(it) == joinPath(Kind.LAYOUTS.folder, fileName) }
    }

    fun encode(key: String, json: String): ByteArray? {
        val s = slotOf(key) ?: return null
        val layout = PadLayout.fromJson(json, PadLayout.default(s.family, s.landscape))
        return LayoutFile.encode(s.family, s.landscape, layout, preset = s.preset, variant = s.variant).toByteArray(Charsets.UTF_8)
    }

    /** Called for every change of the stored layouts. A reset layout is not removed publicly (the file stays the player's). */
    fun export(raw: Map<String, String>) {
        val kept = HashSet<String>()
        for ((k, v) in raw) {
            val path = pathOf(k) ?: continue
            encode(k, v)?.let { StorageHub.export(path, it); kept += path }
        }
        // E3-J: a slot reset to its default has no file any more; its old file is withdrawn (unchanged by the player only)
        StorageHub.unexportMissing(Kind.LAYOUTS.folder, kept)
    }

    suspend fun restore(store: LayoutStore): RestoreReport {
        val t = StorageHub.tree() ?: return RestoreReport()
        val names = runCatching { t.list(Kind.LAYOUTS.folder) }.getOrNull().orEmpty().filter { !it.isDir }.map { it.name }
        val current = store.raw.first()
        var rep = RestoreReport()
        for (n in names) {
            val key = keyOf(n) ?: continue
            val s = slotOf(key)!!
            val path = joinPath(Kind.LAYOUTS.folder, n)
            val text = StorageHub.core.readPublicText(path) ?: run { rep += RestoreReport(rejected = listOf(path to "unreadable")); null } ?: continue
            val ok = LayoutFile.decode(text, s.family) as? LayoutFile.Result.Ok
            if (ok == null || (ok.landscape != null && ok.landscape != s.landscape) || ok.variant != s.variant) { rep += RestoreReport(rejected = listOf(path to "not a layout file")); continue }
            val def = PadLayout.default(s.family, s.landscape)
            val mine = current[key]
            when {
                mine == null -> { store.putRaw(key, ok.json); StorageHub.onEvents { StorageHub.core.adoptPublicText(path, text.toByteArray(Charsets.UTF_8)) }; rep += RestoreReport(restored = listOf(path)) }
                PadLayout.fromJson(mine, def) == PadLayout.fromJson(ok.json, def) -> { StorageHub.onEvents { StorageHub.core.adoptPublicText(path, text.toByteArray(Charsets.UTF_8)) }; rep += RestoreReport(identical = listOf(path)) }
                else -> { StorageHub.onEvents { StorageHub.core.engine.markConflict(path, ConflictKind.PUBLIC_CHANGED) }; rep += RestoreReport(conflicts = listOf(path)) }
            }
        }
        return rep
    }

    /** A layout file of a backup: its store key and layout JSON, or null when it is not a valid layout of that name. */
    fun decodeFile(path: String, bytes: ByteArray): Pair<String, String>? {
        val k = keyOf(path.substringAfterLast('/')) ?: return null
        val s = slotOf(k)!!
        val ok = LayoutFile.decode(bytes.toString(Charsets.UTF_8), s.family) as? LayoutFile.Result.Ok ?: return null
        if ((ok.landscape != null && ok.landscape != s.landscape) || ok.variant != s.variant) return null
        return k to ok.json
    }

    /** Canonical JSON of a stored layout (equal layouts give equal text), or null for an unknown key. */
    fun canonical(key: String, json: String): String? {
        val s = slotOf(key) ?: return null
        return PadLayout.fromJson(json, PadLayout.default(s.family, s.landscape)).toJson()
    }

    /** "导入公共版本" of a layout conflict: the file must decode as a layout of the same family and direction. */
    fun importer(store: LayoutStore): (String, ByteArray) -> String? = { path, bytes ->
        val k = keyOf(path.substringAfterLast('/'))
        if (k == null) "not a layout file" else {
            val s = slotOf(k)!!
            val ok = LayoutFile.decode(bytes.toString(Charsets.UTF_8), s.family) as? LayoutFile.Result.Ok
            if (ok == null || (ok.landscape != null && ok.landscape != s.landscape) || ok.variant != s.variant) "not a layout file"
            else { kotlinx.coroutines.runBlocking { store.putRaw(k, ok.json) }; null }
        }
    }
}
