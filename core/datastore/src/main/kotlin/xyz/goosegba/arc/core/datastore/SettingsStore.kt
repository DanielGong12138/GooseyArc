// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import xyz.goosegba.arc.core.model.LibraryQuery
import xyz.goosegba.arc.core.model.LibrarySort
import xyz.goosegba.arc.core.model.LibraryView
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.SettingDef

private val Context.globalSettings: DataStore<Preferences> by preferencesDataStore(name = "global_settings")

/**
 * Global settings + library UI state (SETTINGS_SPEC §3, §3.6).
 * Per-game overrides (scope PER_GAME) will use a separate store keyed by game id (Phase 2).
 */
class SettingsStore(context: Context) {
    private val store = context.applicationContext.globalSettings

    val prefs: Flow<Preferences> = store.data

    private val revs = java.util.concurrent.atomic.AtomicLong(0)
    private val revFlow = MutableStateFlow(0L)
    /**
     * E4-D: in-process write counter. It advances with every write to this store — any key, any source (settings
     * screens, sync, recovery, reset) — even when the value written equals the one before, which a screen watching
     * values alone cannot see (A → B → A within one frame). Taken inside the store transaction, so it orders writes.
     */
    val revision: StateFlow<Long> = revFlow

    /** Every write goes through here (one store transaction each) so [revision] counts it. */
    private suspend fun write(block: (MutablePreferences) -> Unit): Preferences {
        var r = 0L
        val p = store.edit { block(it); r = revs.incrementAndGet() }
        revFlow.update { maxOf(it, r) }
        return p
    }

    fun bool(def: SettingDef.Toggle): Flow<Boolean> = store.data.map { it[booleanPreferencesKey(def.key)] ?: def.default }
    fun int(def: SettingDef.Range): Flow<Int> = store.data.map { (it[intPreferencesKey(def.key)] ?: def.default).coerceIn(def.min, def.max) }
    fun string(def: SettingDef.Choice): Flow<String> = store.data.map { it[stringPreferencesKey(def.key)]?.takeIf { v -> v in def.options } ?: def.default }

    fun read(p: Preferences, def: SettingDef): Any = when (def) {
        is SettingDef.Toggle -> p[booleanPreferencesKey(def.key)] ?: def.default
        is SettingDef.Range -> (p[intPreferencesKey(def.key)] ?: def.default).coerceIn(def.min, def.max)
        is SettingDef.Choice -> p[stringPreferencesKey(def.key)]?.takeIf { it in def.options } ?: def.default
    }

    suspend fun setBool(def: SettingDef.Toggle, v: Boolean) = write { it[booleanPreferencesKey(def.key)] = v }
    suspend fun setInt(def: SettingDef.Range, v: Int) = write { it[intPreferencesKey(def.key)] = v.coerceIn(def.min, def.max) }
    suspend fun setString(def: SettingDef.Choice, v: String) {
        require(v in def.options) { "invalid option $v for ${def.key}" }
        write { it[stringPreferencesKey(def.key)] = v }
    }

    /** E2-G "重置设置": every stored value goes; defaults apply again. */
    suspend fun clearAll() = write { it.clear() }

    // ---- E0-S portable settings (Settings/settings.json, Controllers/controllers.json) ----
    /** Stored values by key (only what the player changed; defaults are not stored). */
    suspend fun rawValues(): Map<String, Any> = store.data.first().asMap().mapKeys { it.key.name }

    /** Recovery: writes values that came back from the public folder (types as exported). */
    suspend fun putRaw(values: Map<String, Any>) = write { p ->
        for ((k, v) in values) when (v) {
            is Boolean -> p[booleanPreferencesKey(k)] = v
            is Int -> p[intPreferencesKey(k)] = v
            is String -> p[stringPreferencesKey(k)] = v
        }
    }

    /**
     * A structured portable setting stored as text under its own key (E3: quick menu per family and orientation). Kept
     * with the other values, so it goes to Settings/settings.json, the full backup and recovery like every setting.
     */
    fun text(key: String): Flow<String?> = store.data.map { it[stringPreferencesKey(key)] }
    /**
     * E4-D: read-modify-write of one text value in a single store transaction, so another write cannot land between
     * the read and the write (a field changed elsewhere is never put back to an older value). Returns the value written
     * and the [revision] of this write.
     */
    suspend fun updateText(key: String, f: (String?) -> String?): Pair<String?, Long> {
        val k = stringPreferencesKey(key)
        var out: String? = null; var r = 0L
        store.edit { p -> val v = f(p[k]); out = v; if (v == null) p.remove(k) else p[k] = v; r = revs.incrementAndGet() }
        revFlow.update { maxOf(it, r) }
        return out to r
    }
    suspend fun setText(key: String, v: String?) = write { if (v == null) it.remove(stringPreferencesKey(key)) else it[stringPreferencesKey(key)] = v }

    /** Removes stored values (undo of a restore): the defaults apply again. */
    suspend fun removeRaw(keys: Collection<String>) = write { p ->
        val names = keys.toSet()
        p.asMap().keys.filter { it.name in names }.forEach { p.remove(it) }
    }

    // ---- controller key mapping (F-PAD-02, global): custom bindings only; the defaults are GamepadMapping.default ----
    private val kPadMap = stringPreferencesKey("padMapping")
    val padMapping: Flow<Map<Int, PadFunction>> = store.data.map { GamepadMapping.decode(it[kPadMap]) }

    /** Binds [keyCode] to [f]; a key does one thing, and a function keeps only its newest key. */
    suspend fun bindPad(keyCode: Int, f: PadFunction) = write { p ->
        val m = GamepadMapping.decode(p[kPadMap]).filter { (k, v) -> k != keyCode && v != f } + (keyCode to f)
        p[kPadMap] = GamepadMapping.encode(m)
    }

    /** "恢复默认": clears every custom binding. */
    suspend fun resetPadMapping() = write { it.remove(kPadMap) }

    // ---- E6-C (X-INPUT-06): per-platform mapping. A platform without its own mapping uses the global one above. ----
    private fun kPadMapOf(family: String) = stringPreferencesKey("padMapping.$family")
    private val padFlows = java.util.concurrent.ConcurrentHashMap<String, Flow<Map<Int, PadFunction>>>()

    /** The mapping a game of [family] (GB / GBA / NDS) uses: its own if set, else the global one. Same Flow per family. */
    fun padMappingFor(family: String): Flow<Map<Int, PadFunction>> = padFlows.getOrPut(family) {
        store.data.map { p -> p[kPadMapOf(family)]?.let { GamepadMapping.decode(it) } ?: GamepadMapping.decode(p[kPadMap]) }
    }

    /** Whether [family] has its own mapping. */
    fun padMappingOwn(family: String): Flow<Boolean> = store.data.map { it[kPadMapOf(family)] != null }

    /** Binds for one platform only; its own mapping starts as a copy of the global one. */
    suspend fun bindPadFor(family: String, keyCode: Int, f: PadFunction) = write { p ->
        val cur = p[kPadMapOf(family)]?.let { GamepadMapping.decode(it) } ?: GamepadMapping.decode(p[kPadMap])
        p[kPadMapOf(family)] = GamepadMapping.encode(cur.filter { (k, v) -> k != keyCode && v != f } + (keyCode to f))
    }

    /** Both halves must be applied together even if a second tap arrives before recomposition. */
    suspend fun swapPadFaces(family: String?, xy: Boolean) = write { p ->
        val key = if (family == null) kPadMap else kPadMapOf(family)
        val current = GamepadMapping.decode(p[key] ?: p[kPadMap])
        GamepadMapping.swapFaces(current, xy)?.let { p[key] = GamepadMapping.encode(it) }
    }

    /** The platform goes back to the global mapping. */
    suspend fun resetPadMappingFor(family: String) = write { it.remove(kPadMapOf(family)) }

    // ---- library UI state (F-LIB-06/07/08/09/10: "selection is remembered") ----
    private val kPlatform = stringPreferencesKey("platform")
    private val kFavOnly = booleanPreferencesKey("favOnly")
    private val kSort = stringPreferencesKey("sort")
    private val kGroup = booleanPreferencesKey("group")
    private val kView = stringPreferencesKey("view")

    val libraryQuery: Flow<LibraryQuery> = store.data.map { p ->
        LibraryQuery(
            platform = p[kPlatform]?.let { runCatching { Platform.valueOf(it) }.getOrNull() },
            favoritesOnly = p[kFavOnly] ?: false,
            sort = p[kSort]?.let { runCatching { LibrarySort.valueOf(it) }.getOrNull() } ?: LibrarySort.RECENT,
            groupSeries = p[kGroup] ?: true,
            view = p[kView]?.let { runCatching { LibraryView.valueOf(it) }.getOrNull() } ?: LibraryView.SLOTS,
        )
    }

    suspend fun saveLibraryQuery(q: LibraryQuery) = write {
        if (q.platform == null) it.remove(kPlatform) else it[kPlatform] = q.platform!!.name
        it[kFavOnly] = q.favoritesOnly
        it[kSort] = q.sort.name
        it[kGroup] = q.groupSeries
        it[kView] = q.view.name
    }
}
