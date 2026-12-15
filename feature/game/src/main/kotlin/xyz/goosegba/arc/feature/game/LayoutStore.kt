// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.padLayouts: DataStore<Preferences> by preferencesDataStore(name = "pad_layouts")

/**
 * Saved virtual-pad layouts: one per layout family (GB / GBA / NDS) and orientation (INPUT_SPEC §5
 * "横竖屏各一套"、"NDS 单独保存"). Also remembers the editor grid switch.
 */
class LayoutStore(context: Context) {
    private val store = context.applicationContext.padLayouts
    private fun key(f: LayoutFamily, landscape: Boolean) = stringPreferencesKey("layout_${f.name}_${if (landscape) "land" else "port"}")
    private val grid = booleanPreferencesKey("editor_grid")

    /** E0-S: every saved layout as stored (key "layout_…" → layout JSON), for the public Layouts/ folder. */
    val raw: Flow<Map<String, String>> = store.data.map { p ->
        p.asMap().entries.filter { it.key.name.startsWith("layout_") && it.value is String }.associate { it.key.name to it.value as String }
    }

    /** Recovery: stores a layout that came back from the public folder (already checked by LayoutFile.decode). */
    suspend fun putRaw(key: String, json: String) = store.edit { it[stringPreferencesKey(key)] = json }
    /** Removes a stored layout (undo of a restore): the default applies again. */
    suspend fun removeRaw(key: String) = store.edit { it.remove(stringPreferencesKey(key)) }

    /** E2-G "重置设置": every custom layout goes; the presets apply again. */
    suspend fun clearAll() = store.edit { it.clear() }

    fun layout(f: LayoutFamily, landscape: Boolean): Flow<PadLayout> =
        store.data.map { PadLayout.fromJson(it[key(f, landscape)], PadLayout.default(f, landscape)) }

    /** True when the user saved a layout for this family and orientation ("自定义" in the pause subtitle). */
    fun isCustom(f: LayoutFamily, landscape: Boolean): Flow<Boolean> = store.data.map { it[key(f, landscape)] != null }

    suspend fun save(f: LayoutFamily, landscape: Boolean, layout: PadLayout) = store.edit { it[key(f, landscape)] = layout.toJson() }

    /** "恢复默认": removes the saved layout of this family and orientation only. */
    suspend fun reset(f: LayoutFamily, landscape: Boolean) = store.edit { it.remove(key(f, landscape)) }

    // ---- E3-F single-hand and mirrored layouts (X-INPUT-01): own slots beside the original, same format, same sync /
    // backup path ("layout_GBA_land_LEFT" → Layouts/GBA-land-LEFT.json). The original layout's key never changes.
    private fun key(f: LayoutFamily, landscape: Boolean, v: LayoutVariant) =
        stringPreferencesKey("layout_${f.name}_${if (landscape) "land" else "port"}" + (if (v == LayoutVariant.STANDARD) "" else "_" + v.name))

    /** A saved variant layout (null = never saved: the caller builds it for the current canvas). */
    fun variantLayout(f: LayoutFamily, landscape: Boolean, v: LayoutVariant): Flow<PadLayout?> =
        store.data.map { p -> p[key(f, landscape, v)]?.let { PadLayout.fromJson(it, PadLayout.default(f, landscape)) } }
    suspend fun saveVariant(f: LayoutFamily, landscape: Boolean, v: LayoutVariant, layout: PadLayout) = store.edit { it[key(f, landscape, v)] = layout.toJson() }
    suspend fun resetVariant(f: LayoutFamily, landscape: Boolean, v: LayoutVariant) = store.edit { it.remove(key(f, landscape, v)) }
    fun variantSaved(f: LayoutFamily, landscape: Boolean, v: LayoutVariant): Flow<Boolean> = store.data.map { it[key(f, landscape, v)] != null }

    private fun presetKey(kind: NdsLayoutKind, v: LayoutVariant) =
        stringPreferencesKey("layout_NDS_port_${kind.name}" + (if (v == LayoutVariant.STANDARD) "" else "_" + v.name))
    fun presetVariantLayout(kind: NdsLayoutKind, v: LayoutVariant, defaults: PadLayout): Flow<PadLayout?> =
        store.data.map { p -> p[presetKey(kind, v)]?.let { PadLayout.fromJson(it, defaults) } }
    suspend fun savePresetVariant(kind: NdsLayoutKind, v: LayoutVariant, layout: PadLayout) = store.edit { it[presetKey(kind, v)] = layout.toJson() }
    suspend fun resetPresetVariant(kind: NdsLayoutKind, v: LayoutVariant) = store.edit { it.remove(presetKey(kind, v)) }
    fun presetVariantSaved(kind: NdsLayoutKind, v: LayoutVariant): Flow<Boolean> = store.data.map { it[presetKey(kind, v)] != null }

    // ---- NDS portrait presets (batch 5, X-NDS-P7): one key layout per preset, apart from the family layouts.
    private fun presetKey(kind: NdsLayoutKind) = presetKey(kind, LayoutVariant.STANDARD)

    /** The saved keys of [kind] on top of [defaults] (the preset's own places for the current view). */
    fun presetLayout(kind: NdsLayoutKind, defaults: PadLayout): Flow<PadLayout> = store.data.map { PadLayout.fromJson(it[presetKey(kind)], defaults) }
    fun presetIsCustom(kind: NdsLayoutKind): Flow<Boolean> = store.data.map { it[presetKey(kind)] != null }
    suspend fun savePreset(kind: NdsLayoutKind, layout: PadLayout) = store.edit { it[presetKey(kind)] = layout.toJson() }
    suspend fun resetPreset(kind: NdsLayoutKind) = store.edit { it.remove(presetKey(kind)) }

    // ---- NDS stylus / touch screen ("触控笔设置"): global, every NDS layout.
    private val touchFirst = booleanPreferencesKey("nds_touch_first")
    val ndsTouchFirst: Flow<Boolean> = store.data.map { it[touchFirst] ?: false }
    suspend fun setNdsTouchFirst(on: Boolean) = store.edit { it[touchFirst] = on }
    private val stylusDot = booleanPreferencesKey("nds_stylus_dot")
    private val stylusEdge = booleanPreferencesKey("nds_stylus_edge")
    val ndsStylusDot: Flow<Boolean> = store.data.map { it[stylusDot] ?: false }
    /** F-NDS-04 default: a drag that leaves the lower screen keeps going along its edge. */
    val ndsStylusEdge: Flow<Boolean> = store.data.map { it[stylusEdge] ?: true }
    suspend fun setNdsStylusDot(on: Boolean) = store.edit { it[stylusDot] = on }
    suspend fun setNdsStylusEdge(on: Boolean) = store.edit { it[stylusEdge] = on }

    val gridOn: Flow<Boolean> = store.data.map { it[grid] ?: false }

    private val ndsSingleHint = booleanPreferencesKey("nds_single_hint_shown")
    /** NDS_SPEC §3 / F-NDS-09: the single-screen explanation is shown only once. */
    val ndsSingleHintShown: Flow<Boolean> = store.data.map { it[ndsSingleHint] ?: false }
    suspend fun setNdsSingleHintShown(shown: Boolean = true) = store.edit { it[ndsSingleHint] = shown }
    suspend fun setGrid(on: Boolean) = store.edit { it[grid] = on }
}
