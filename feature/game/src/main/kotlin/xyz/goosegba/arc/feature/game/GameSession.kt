// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.graphics.Bitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.gamedata.BackupResult
import xyz.goosegba.arc.core.gamedata.BackupSource
import xyz.goosegba.arc.core.gamedata.CheatLines
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind
import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.GbaSaveType
import xyz.goosegba.arc.core.gamedata.RewindBuffer
import xyz.goosegba.arc.core.gamedata.RewindPolicy
import xyz.goosegba.arc.core.gamedata.SavImport
import xyz.goosegba.arc.core.gamedata.SavRules
import xyz.goosegba.arc.core.gamedata.SaveKind
import xyz.goosegba.arc.core.gamedata.SlotLoad
import xyz.goosegba.arc.core.gamedata.StateCompat
import xyz.goosegba.arc.core.gamedata.StateDecode
import xyz.goosegba.arc.core.gamedata.StateFile
import xyz.goosegba.arc.core.gamedata.StateHeader
import xyz.goosegba.arc.core.gamedata.StateProblem
import xyz.goosegba.arc.core.gamedata.isNoSpace
import xyz.goosegba.arc.core.gamedata.newStateHeader
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.CheatFormat
import xyz.goosegba.arc.engine.api.CoreCapability
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.CoreSession
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/** ABI version of ga_core.h the runtime speaks (GA_CORE_ABI_VERSION). */
const val CORE_ABI_VERSION = 1

/** User-visible outcome of a save / load action; the screen turns it into text. */
sealed interface SaveEvent {
    data class Saved(val slot: Int, val thumbnail: ByteArray) : SaveEvent
    /** [undoable]: the progress before this load was kept (E3-B) and [GameSession.undoLoad] can bring it back. */
    /** [oldType]: the snapshot was made under another GBA save type, which this run now uses (D-127: say so). */
    /** [savKept] (D-133): the state replaced the in-game save; the save it replaced was kept as a backup first. */
    data class Loaded(val slot: Int, val fromPrevious: Boolean, val undoable: Boolean = false, val oldType: GbaSaveType? = null, val savKept: Boolean = false) : SaveEvent
    /** E3-B: the progress from before the last load is back. */
    data object LoadUndone : SaveEvent
    /** E3-B: the progress could not be kept before loading, so nothing was loaded. */
    data class ProtectFailed(val noSpace: Boolean) : SaveEvent
    /** Nothing saved in [slot]; -1 = no progress kept from before a load (nothing to undo). */
    data class SlotEmpty(val slot: Int) : SaveEvent
    data class LoadFailed(val problem: StateProblem) : SaveEvent
    data class Incompatible(val compat: StateCompat) : SaveEvent
    data class SaveFailed(val noSpace: Boolean) : SaveEvent
    /** The slot holds a save locked in the vault (E2-C): nothing was written. */
    data class SlotLocked(val slot: Int) : SaveEvent
    data object Unsupported : SaveEvent
    data class Rewound(val millis: Long) : SaveEvent
    data object RewindTooShort : SaveEvent
    data class ResumeFailed(val problem: StateProblem?) : SaveEvent
    data class StartBackupFailed(val noSpace: Boolean) : SaveEvent
    data class ReserveFailed(val dummy: Unit = Unit) : SaveEvent
    /**
     * D-125 §十三 (M8-NOTE-01): [slot] (−2: the continue point) was made under the GBA save type [old] while the setting is
     * [now]. Nothing was loaded: the player decides (loading it brings [old] back for this run; the SAV is not changed).
     */
    data class OldSaveType(val slot: Int, val old: GbaSaveType, val now: GbaSaveType) : SaveEvent
    /** D-125: the older continue point was kept in [slot] (−1: as a file, no empty slot) and the game runs on the new type. */
    data class KeptOldContinuePoint(val slot: Int) : SaveEvent
    /** D-125: the older continue point was loaded on the player's choice; this run uses [type]. */
    data class ResumedOldType(val type: GbaSaveType) : SaveEvent
    /** D-127: the older continue point could not be kept; it is left in place and not replaced in this run. */
    data object KeepOldFailed : SaveEvent
}

/** A compatible slot header does not guarantee that the core accepts its payload. */
internal fun CoreSession.loadStartingSlot(slot: Int, state: ByteArray, fromPrevious: Boolean): SaveEvent =
    if (loadState(state) == CoreResult.OK) SaveEvent.Loaded(slot, fromPrevious)
    else SaveEvent.LoadFailed(StateProblem.UNSUPPORTED_FORMAT)

/** mGBA exposes save RAM but does not implement the optional explicit flush operation. */
internal fun CoreSession.captureSavForFlush(accept: (ByteArray) -> Unit): Boolean {
    when (flushSave()) {
        CoreResult.OK -> Unit
        CoreResult.UNSUPPORTED -> if (CoreCapability.FORCE_FLUSH in info.capabilities) return false
        else -> return false
    }
    if (saveRamDirty()) {
        val bytes = saveRam() ?: return false
        accept(bytes)
        markSaveRamClean()
    }
    return true
}

/** In-game save state ("游戏内存档暂时写不进去…" / "已恢复正常写入", SAVE_SPEC §2.2). */
enum class SavWriteStatus { OK, FAILING, FAILING_NO_SPACE, RECOVERED }

/**
 * Ties one running game to its stored data (batch 4): SAV load / auto-write / forced flush, start-of-game
 * backup, save-state slots, the continue point, rewind and memory reads. All core work goes through
 * [GameRuntime.onCore]; all file work runs on one serial I/O thread so writes never overlap.
 *
 * With MockCore every snapshot and SAV written here is a clearly marked development test file
 * (header `testCore=true`); it can never be loaded by a real core, and vice versa.
 */
class GameSession(
    val runtime: GameRuntime,
    val data: GameDataStore,
    val title: String,
    val platform: Platform,
    /** Slot to load right after start (from the library's slot list), or null. */
    private val startSlot: Int?,
    /** "从游戏内存档启动": skip the continue point this time (it is not deleted). */
    private val skipResume: Boolean,
) {
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "ga-saves") }
    private val ioDispatcher = io.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _events = MutableStateFlow<SaveEvent?>(null)
    val events: StateFlow<SaveEvent?> = _events.asStateFlow()
    fun consumeEvent() { _events.value = null }

    private val _sav = MutableStateFlow(SavWriteStatus.OK)
    val savStatus: StateFlow<SavWriteStatus> = _sav.asStateFlow()

    /** Bumped whenever slots change, so the timeline re-reads them. */
    private val _slotsVersion = MutableStateFlow(0)
    val slotsVersion: StateFlow<Int> = _slotsVersion.asStateFlow()

    fun bumpSlots() { _slotsVersion.value++ }

    private val pendingSav = AtomicReference<ByteArray?>(null)
    @Volatile var resumedFromContinue = false
        private set

    /**
     * D-125 §十三: the GBA save type this run really uses — the setting at start, or the older type a loaded snapshot
     * brought back. Null when not tracked (not GBA, or a test core that ignores the type). Every snapshot this run writes
     * is recorded under it ([GameDataStore.saveTypes]), so a later load knows which type it brings back.
     */
    @Volatile var runType: GbaSaveType? = null
        private set
    private var runTypeBeforeLoad: GbaSaveType? = null
    /** D-125: a continue point held back at start because it was made under another save type (the player decides). */
    /** D-127: the continue point that could not be kept is left untouched for the rest of this run. */
    @Volatile private var keepResumeFile = false
    // A rejected continue point must survive background, switch and reset. Unlike D-127's
    // explicit "keep old type" choice, a save has not succeeded in this case.
    @Volatile private var rejectedResume = false
    @Volatile private var heldResume: Pair<StateFile, GbaSaveType>? = null

    /** The older save type [h] would bring back (null: same as the setting, or not tracked). */
    private fun oldTypeOf(h: StateHeader): GbaSaveType? = if (runType == null) null else runCatching { data.saveTypes.mismatch(h.stableId) }.getOrNull()
    private fun recordRunType(stableId: String?) {
        val t = runType ?: return
        if (stableId != null) runCatching { data.saveTypes.record(stableId, t) }
    }

    val coreStamp: CoreStamp?
        get() = runtime.info?.let { CoreStamp(it.id, it.name, it.version, CORE_ABI_VERSION, it.isTestCore) }

    val canSaveStates get() = CoreCapability.SAVESTATE in runtime.capabilities
    @Volatile var hasBatteryRam = false
        private set

    /**
     * E3-B: the kept progress-before-load belongs to this session and to the last load only. Armed by a protected load,
     * disarmed by any other load, a failed protection, a successful undo and the end of the session. In memory only.
     */
    @Volatile private var undoArmed = false
    val canUndoLoad get() = undoArmed

    /** Install hooks only. No files are touched until the worker owns the session gate. */
    fun prepare(realCoreId: String? = null) {
        runtime.onLoaded = { s ->
            if (realCoreId != null) RealCoreSaves.separateFromMockCore(data, realCoreId)
            onCoreLoaded(s)
        }
        runtime.onSaveRamChanged = { bytes -> queueSavWrite(bytes) }
    }

    // A pre-imported NDS image may need padding or a DeSmuME trailer removed once
    // the cart size is known. Apply the same rules after reset, without rewriting the file.
    private fun loadStoredSav(s: CoreSession, bytes: ByteArray): Int {
        val result = s.loadSaveRam(bytes)
        if (platform.filterGroup != Platform.NDS || result != CoreResult.INVALID) return result
        val size = s.saveRam()?.size ?: return result
        if (size == 0 || size == bytes.size) return result
        val fit = SavRules.importNdsBytes(bytes, size)
        return if (fit is SavImport.Ok && fit.data.size == size) s.loadSaveRam(fit.data) else result
    }

    private fun onCoreLoaded(s: CoreSession) {
        // The previous writer has finished. Back up the exact bytes being loaded, before new writes.
        data.cleanInterrupted()
        data.beforeLoad.delete() // E3-B: a copy from an earlier session is never undoable in this one
        val initial = data.sav.read()
        val backup = data.backups.create(initial, BackupSource.START)
        if (backup is BackupResult.Failed) _events.value = SaveEvent.StartBackupFailed(backup.noSpace)
        // 1) the in-game save
        initial?.let { bytes ->
            val result = loadStoredSav(s, bytes)
            if (platform.filterGroup == Platform.NDS && result != CoreResult.OK) {
                // Starting with a blank chip could overwrite the rejected image on the first dirty poll.
                runtime.failCore(result)
                return
            }
        }
        if (runtime.state.value is RuntimeState.Failed) return
        val ram = s.saveRam()
        hasBatteryRam = ram != null && ram.isNotEmpty()
        ram?.let { data.sav.rememberReportedSize(it.size) }
        // D-124 M-5: this game's stored cheats (its own list only; a switched-to game brings its own)
        applyCheatsOn(s, runCatching { data.cheats.list() }.getOrDefault(emptyList()).also(cheatEdits::loaded))
        val stamp = CoreStamp(s.info.id, s.info.name, s.info.version, CORE_ABI_VERSION, s.info.isTestCore)
        xyz.goosegba.arc.core.data.backup.BackupHub.noteCore(platform, stamp) // E2: core type and version for backups
        runType = if (platform.filterGroup == Platform.GBA && !s.info.isTestCore) runCatching { data.saveTypes.current() }.getOrNull() else null
        if (CoreCapability.SAVESTATE !in s.info.capabilities) return
        // 2) a slot chosen in the library, else 3) the continue point
        if (startSlot != null) {
            when (val l = data.slots.load(startSlot, stamp, platform)) {
                is SlotLoad.Ok -> {
                    val old = oldTypeOf(l.file.header)
                    if (old != null) _events.value = SaveEvent.OldSaveType(startSlot, old, data.saveTypes.current())
                    else _events.value = s.loadStartingSlot(startSlot, l.file.state, l.fromPrevious)
                }
                SlotLoad.Empty -> _events.value = SaveEvent.SlotEmpty(startSlot)
                is SlotLoad.Invalid -> _events.value = SaveEvent.LoadFailed(l.problem)
                is SlotLoad.Incompatible -> _events.value = SaveEvent.Incompatible(l.compat)
            }
        } else if (!skipResume) {
            when (val r = data.resume.read()) {
                null -> Unit
                is StateDecode.Ok -> {
                    val c = xyz.goosegba.arc.core.gamedata.StateContainer.compat(r.file.header, data.contentId, stamp, platform)
                    val old = if (c == StateCompat.Ok) oldTypeOf(r.file.header) else null
                    if (old != null) {
                        // D-125 §十三: never bring the older type back silently; the game starts from its SAV meanwhile
                        heldResume = r.file to old
                        _events.value = SaveEvent.OldSaveType(-2, old, data.saveTypes.current())
                    } else if (c == StateCompat.Ok && s.loadState(r.file.state) == CoreResult.OK) resumedFromContinue = true
                    else {
                        rejectedResume = true
                        _events.value = SaveEvent.ResumeFailed(null)
                    }
                }
                is StateDecode.Invalid -> {
                    rejectedResume = true
                    _events.value = SaveEvent.ResumeFailed(r.problem)
                }
            }
        }
        if (runtime.state.value is RuntimeState.Failed) return
        // 4) reserve space for empty slots (SAVE_SPEC §7)
        // D-133 round 2: what a slot file of this game takes on disk (an NDS state, ~19 MB, is stored deflated), not
        // the raw state size: 10 raw NDS reservations would hold ~190 MB per game.
        val st = s.saveState()
        if (st != null && st.isNotEmpty()) scope.launch(ioDispatcher) {
            if (!data.slots.reserveEmpty(xyz.goosegba.arc.core.gamedata.StateContainer.reserveSizeFor(st))) _events.value = SaveEvent.ReserveFailed()
        }
    }

    // ---- SAV ----------------------------------------------------------------------------------------

    /**
     * D-104: set when a reset started but its result cannot be confirmed. From then on this session writes nothing —
     * no SAV, no continue point, no save state — so a half-initialised core can never replace good data on disk.
     */
    @Volatile var coreStateUnknown = false
        private set

    private fun queueSavWrite(bytes: ByteArray) {
        if (coreStateUnknown) return
        pendingSav.set(bytes)
        scope.launch(ioDispatcher) { writePendingSav() }
    }

    private suspend fun writePendingSav() {
        if (coreStateUnknown) { pendingSav.set(null); return }
        val bytes = pendingSav.get() ?: return
        try {
            data.sav.write(bytes)
            pendingSav.compareAndSet(bytes, null)
            if (_sav.value == SavWriteStatus.FAILING || _sav.value == SavWriteStatus.FAILING_NO_SPACE) _sav.value = SavWriteStatus.RECOVERED
        } catch (e: java.io.IOException) {
            // The game keeps running with the newest data in memory; retry automatically (SAVE_SPEC §2.2).
            _sav.value = if (isNoSpace(e)) SavWriteStatus.FAILING_NO_SPACE else SavWriteStatus.FAILING
            scope.launch { delay(2000); withContext(ioDispatcher) { writePendingSav() } }
        }
    }

    fun acknowledgeSavStatus() { if (_sav.value == SavWriteStatus.RECOVERED) _sav.value = SavWriteStatus.OK }

    /** Forces the SAV to disk (menu opened, background, leaving; SAVE_SPEC §2.1 ②③). Returns false if it could not be written. */
    suspend fun flushSav(): Boolean {
        if (coreStateUnknown) return false
        val captured = try {
            runtime.onCore { s -> s.captureSavForFlush(pendingSav::set) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Still drain an earlier snapshot. Never claim it covers the failed capture.
            false
        }
        withContext(ioDispatcher) { writePendingSav() }
        return captured == true && pendingSav.get() == null
    }

    // ---- save states --------------------------------------------------------------------------------

    private fun thumbnailPng(): ByteArray {
        val frame = runtime.frame() ?: return ByteArray(0)
        val w = 160
        val h = (frame.height * w / frame.width.coerceAtLeast(1)).coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(frame, w, h, false)
        try { return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
        finally { if (small !== frame) small.recycle() } // X-GPQ-08: private temporary (never the runtime's frame)
    }

    private fun header(kind: SaveKind, slot: Int): StateHeader? = if (coreStateUnknown) null else coreStamp?.let { newStateHeader(data.contentId, title, platform, it, kind, slot) }

    /**
     * P6 §8.3: number of save state operations running (save, load, undo load). While above zero a back must not close
     * the menu or leave the game (BackGuard).
     */
    private val _busy = MutableStateFlow(0)
    val busy: StateFlow<Int> = _busy.asStateFlow()
    private suspend fun <T> op(block: suspend () -> T): T {
        _busy.update { it + 1 }
        try { return block() } finally { _busy.update { it - 1 } }
    }

    suspend fun saveSlot(slot: Int): SaveEvent = op { saveSlotNow(slot) }
    private suspend fun saveSlotNow(slot: Int): SaveEvent {
        if (!canSaveStates) return SaveEvent.Unsupported.also { _events.value = it }
        val snap = runtime.onCore { s -> s.saveState()?.let { it to thumbnailPng() } }
        val h = header(SaveKind.SAVE_STATE, slot)
        val ev = if (snap == null || h == null) SaveEvent.SaveFailed(false) else withContext(ioDispatcher) {
            try {
                val saved = data.slots.save(slot, h, snap.first, snap.second)
                recordRunType(saved.stableId)
                SaveEvent.Saved(slot, snap.second)
            } catch (e: xyz.goosegba.arc.core.gamedata.VaultLockedException) {
                SaveEvent.SlotLocked(slot)
            } catch (e: java.io.IOException) {
                SaveEvent.SaveFailed(isNoSpace(e))
            }
        }
        _slotsVersion.value++
        _events.value = ev
        return ev
    }

    /**
     * E3-B: checks [slot] before asking the player anything — the same game, core and state version as [loadSlot]
     * would check. Null = loadable; otherwise the event that explains why not (also shown, like a failed load).
     */
    suspend fun checkLoad(slot: Int): SaveEvent? {
        if (!canSaveStates) return SaveEvent.Unsupported.also { _events.value = it }
        val stamp = coreStamp ?: return SaveEvent.Unsupported.also { _events.value = it }
        val ev = when (val l = withContext(ioDispatcher) { data.slots.load(slot, stamp, platform) }) {
            SlotLoad.Empty -> SaveEvent.SlotEmpty(slot)
            is SlotLoad.Invalid -> SaveEvent.LoadFailed(l.problem)
            is SlotLoad.Incompatible -> SaveEvent.Incompatible(l.compat)
            is SlotLoad.Ok -> null
        }
        if (ev != null) _events.value = ev
        return ev
    }

    /**
     * Loads [slot]. With [protect] (E3-B "读取前进度保护") the current progress is written to [GameDataStore.beforeLoad]
     * first; when that copy cannot be written nothing is loaded ([SaveEvent.ProtectFailed]).
     */
    suspend fun loadSlot(slot: Int, protect: Boolean = false, allowOldType: Boolean = false): SaveEvent = op { loadSlotNow(slot, protect, allowOldType) }
    private suspend fun loadSlotNow(slot: Int, protect: Boolean, allowOldType: Boolean = false): SaveEvent {
        if (!canSaveStates) return SaveEvent.Unsupported.also { _events.value = it }
        if (SessionProbe.loadDelayMs > 0) delay(SessionProbe.loadDelayMs)
        val stamp = coreStamp ?: return SaveEvent.Unsupported
        val ev = when (val l = withContext(ioDispatcher) { data.slots.load(slot, stamp, platform) }) {
            SlotLoad.Empty -> SaveEvent.SlotEmpty(slot)
            is SlotLoad.Invalid -> SaveEvent.LoadFailed(l.problem)
            is SlotLoad.Incompatible -> SaveEvent.Incompatible(l.compat)
            is SlotLoad.Ok -> if (!allowOldType && oldTypeOf(l.file.header) != null) {
                SaveEvent.OldSaveType(slot, oldTypeOf(l.file.header)!!, data.saveTypes.current())
            } else {
                val old = oldTypeOf(l.file.header)
                val guard = protect && canSaveStates
                // Any new load makes an older kept copy wrong: it is dropped before anything else happens.
                undoArmed = false
                val kept: SaveEvent? = keepSavBeforeStateLoad() ?: if (!guard) null else keepBeforeLoad()
                if (kept != null) { dropBeforeLoad(); kept } else {
                    val r = runtime.onCore { s -> s.loadState(l.file.state) }
                    if (r == CoreResult.OK) {
                        runtime.rewind?.clear()
                        runTypeBeforeLoad = runType
                        if (old != null) runType = old // D-125: this run now uses the type the snapshot brought back
                        if (guard) undoArmed = true else dropBeforeLoad()
                        SaveEvent.Loaded(slot, l.fromPrevious, undoable = guard, oldType = old, savKept = statesCarrySav)
                    } else { if (guard) dropBeforeLoad(); SaveEvent.LoadFailed(StateProblem.UNSUPPORTED_FORMAT) }
                }
            }
        }
        _events.value = ev
        return ev
    }

    // ---- D-133: cores whose save states carry the cartridge save memory ------------------------------------------

    /**
     * melonDS and battery-backed FC cartridges keep save memory inside each state. Loading an older state
     * rolls the in-game save back, and the next SAV
     * write would make that final. So before ANY state load during the session (slot, undo, held continue point,
     * rewind) the current in-game save is written ([flushSav]) and kept as a [BackupSource.BEFORE_STATE_LOAD] backup
     * (history, restorable from the save manager); when either fails nothing is loaded ([SaveEvent.ProtectFailed]).
     * At start (continue point / chosen slot, loaded on the core thread in [onCoreLoaded]) the START backup queued by
     * [prepare] already holds the SAV the state replaces, ahead of any SAV write on the same serial I/O thread.
     */
    val statesCarrySav: Boolean get() = runtime.info?.let {
        !it.isTestCore && it.id in STATE_CARRIES_SAV && (it.id != "fc" || hasBatteryRam)
    } == true

    /** Null when the in-game save is on disk and backed up (or the core does not need it); else why not to load. */
    private suspend fun keepSavBeforeStateLoad(): SaveEvent? {
        if (!statesCarrySav) return null
        if (!flushSav()) return SaveEvent.ProtectFailed(false)
        val r = withContext(ioDispatcher) {
            try { data.backups.create(data.sav.read(), BackupSource.BEFORE_STATE_LOAD) } catch (e: java.io.IOException) { BackupResult.Failed(isNoSpace(e)) }
        }
        return (r as? BackupResult.Failed)?.let { SaveEvent.ProtectFailed(it.noSpace) }
    }

    /** Writes the progress-before-load copy; null when it is safely on disk, else the reason not to load. */
    private suspend fun keepBeforeLoad(): SaveEvent? {
        val snap = runtime.onCore { s -> s.saveState()?.let { it to thumbnailPng() } } ?: return SaveEvent.ProtectFailed(false)
        val h = header(SaveKind.SAVE_STATE, -1) ?: return SaveEvent.ProtectFailed(false)
        return withContext(ioDispatcher) {
            try { data.beforeLoad.write(StateFile(h, snap.first, snap.second)); null }
            catch (e: java.io.IOException) { SaveEvent.ProtectFailed(isNoSpace(e)) }
        }
    }

    private suspend fun dropBeforeLoad() { undoArmed = false; withContext(ioDispatcher) { data.beforeLoad.delete() } }

    /**
     * E3-B: brings back the progress from before the last load of this session (once: the copy is removed after use).
     * A failed undo says so and keeps the copy (it is still the right one).
     */
    suspend fun undoLoad(): SaveEvent = op { undoLoadNow() }
    private suspend fun undoLoadNow(): SaveEvent {
        val stamp = coreStamp ?: return SaveEvent.Unsupported.also { _events.value = it }
        val d = if (!undoArmed) null else withContext(ioDispatcher) { data.beforeLoad.read() }
        val ev = when {
            d == null -> SaveEvent.SlotEmpty(-1)
            d !is StateDecode.Ok -> SaveEvent.LoadFailed((d as StateDecode.Invalid).problem)
            else -> when (val c = xyz.goosegba.arc.core.gamedata.StateContainer.compat(d.file.header, data.contentId, stamp, platform)) {
                StateCompat.Ok -> keepSavBeforeStateLoad() ?: run {
                    val r = runtime.onCore { s -> s.loadState(d.file.state) }
                    if (r == CoreResult.OK) { runtime.rewind?.clear(); dropBeforeLoad(); runTypeBeforeLoad?.let { runType = it }; SaveEvent.LoadUndone }
                    else SaveEvent.LoadFailed(StateProblem.UNSUPPORTED_FORMAT)
                }
                else -> SaveEvent.Incompatible(c)
            }
        }
        _events.value = ev
        return ev
    }

    /** Writes the continue point (leaving the game, background; SAVE_SPEC §4). */
    suspend fun writeResume(): Boolean {
        if (!canSaveStates || coreStateUnknown) return false
        // D-127 §八: the older continue point could not be kept anywhere (resolveHeldResume): it is never replaced. This
        // counts as done (true): a game switch may go on, and a reset must NOT delete it as "unwritten" (resetGame step
        // 4) - at the next start it is held back again by its older type, so it is never read as the reset state.
        if (heldResume != null || rejectedResume) return false
        if (keepResumeFile) return true
        val snap = runtime.onCore { s ->
            // This command may have been queued while the game was still starting.
            if (heldResume != null || rejectedResume || keepResumeFile) null
            else s.saveState()?.let { it to thumbnailPng() }
        } ?: return false
        val h = header(SaveKind.RESUME, -1) ?: return false
        return withContext(ioDispatcher) {
            runCatching { data.resume.write(StateFile(h, snap.first, snap.second)) }.isSuccess
                .also { ok -> if (ok) recordRunType((data.resume.read() as? StateDecode.Ok)?.file?.header?.stableId) }
        }
    }

    /**
     * D-125 §十三: the player's answer for a continue point held back at start ([SaveEvent.OldSaveType] with slot −2).
     * [useOld]: load it (this run uses its older type; the SAV is not changed). Otherwise the game keeps running from its
     * SAV on the new type and the continue point is kept in an empty slot named [keptName] (never deleted).
     */
    suspend fun resolveHeldResume(useOld: Boolean, keptName: String): SaveEvent = op {
        val (file, old) = heldResume ?: return@op SaveEvent.SlotEmpty(-1)
        val ev = if (useOld) keepSavBeforeStateLoad() ?: run {
            val r = runtime.onCore { s -> s.loadState(file.state) }
            if (r == CoreResult.OK) { runtime.rewind?.clear(); resumedFromContinue = true; runType = old; SaveEvent.ResumedOldType(old) }
            else SaveEvent.ResumeFailed(StateProblem.UNSUPPORTED_FORMAT)
        } else {
            val slot = withContext(ioDispatcher) { runCatching { data.keepOldContinuePoint(file, keptName, old) }.getOrNull() }
            _slotsVersion.value++
            // not kept: the continue point file stays as it is for the whole run (never replaced on leaving)
            if (slot == null) { keepResumeFile = true; SaveEvent.KeepOldFailed } else SaveEvent.KeptOldContinuePoint(slot)
        }
        if (useOld && ev !is SaveEvent.ResumedOldType) rejectedResume = true
        heldResume = null
        _events.value = ev
        ev
    }

    /** F-RUN-03. A failed or timed-out save keeps the game and its undo copy available to retry. */
    suspend fun saveAndLeave(): Boolean = try {
        kotlinx.coroutines.withTimeoutOrNull(3000) {
            if (!flushSav()) return@withTimeoutOrNull false
            // A deliberately protected continue point must survive leaving. Do not overwrite it
            // or trap the player by requiring a write which this session has explicitly refused.
            if (canSaveStates && !rejectedResume && heldResume == null && !writeResume()) {
                return@withTimeoutOrNull false
            }
            dropBeforeLoad()
            true
        } ?: false
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    /**
     * E3-I (X-PLAY-06, D-097) the strict save before switching to another game: the SAV and (when the core keeps save
     * states) the continue point must both be written. Only this game's private files are written (the authoritative
     * copies); nothing here syncs a public folder, so a public-folder problem can never pass for a failed private save.
     *
     * The write runs as its own job in this session's scope and is never cancelled by the wait: after [SWITCH_SAVE_MS]
     * the switch reports [SwitchSave.TIMEOUT] while the job may still finish. A retry first waits for that job; while it
     * still runs no second save starts ([SwitchSave.STILL_SAVING]), so two switch saves never write the same files (all
     * writes also go through the single "ga-saves" thread). The undo copy ends only after a successful save, so a failed
     * switch keeps everything the player had.
     */
    suspend fun saveForSwitch(): SwitchSave {
        switchSaveJob?.let { prev ->
            if (prev.isActive && kotlinx.coroutines.withTimeoutOrNull(SWITCH_SAVE_MS) { prev.join() } == null) return SwitchSave.STILL_SAVING
        }
        val job = scope.async {
            val n = GameSwitchProbe.writers.incrementAndGet()
            GameSwitchProbe.maxWriters.accumulateAndGet(n) { x, y -> maxOf(x, y) }
            try {
                if (GameSwitchProbe.saveDelayMs > 0) delay(GameSwitchProbe.saveDelayMs)
                when {
                    GameSwitchProbe.failSave || !runCatching { flushSav() }.getOrDefault(false) -> SwitchSave.SAV_FAILED
                    canSaveStates && !runCatching { writeResume() }.getOrDefault(false) -> SwitchSave.RESUME_FAILED
                    else -> SwitchSave.OK
                }
            } finally { GameSwitchProbe.writers.decrementAndGet() }
        }
        switchSaveJob = job
        val r = kotlinx.coroutines.withTimeoutOrNull(SWITCH_SAVE_MS) { job.await() } ?: SwitchSave.TIMEOUT
        if (r == SwitchSave.OK) dropBeforeLoad() // leaving ends the undo: never carried to another game
        return r
    }
    @Volatile private var switchSaveJob: kotlinx.coroutines.Deferred<SwitchSave>? = null

    // ---- Reset Game (D-103, see GameReset.kt) -----------------------------------------------------------

    /**
     * Restarts the game from power-on through the core's own reset (order and failure kinds: GameReset.kt). Never deletes
     * or rewrites a save, save state, backup or setting; only the continue point is replaced by the fresh start, and only
     * after the core reset is confirmed. Runs on the session's own scope: leaving the screen does not cut it in half.
     * Call while the game is held.
     */
    suspend fun resetGame(): ResetOutcome = scope.async {
        val n = GameResetProbe.running.incrementAndGet()
        GameResetProbe.maxRunning.accumulateAndGet(n) { x, y -> maxOf(x, y) }
        try {
            if (coreStateUnknown) return@async ResetOutcome.UNKNOWN
            if (GameResetProbe.delayMs > 0) delay(GameResetProbe.delayMs)
            // 1) a core without reset is refused before anything is written or removed
            val can = runCatching { runtime.onCore { s -> !GameResetProbe.noReset && s.supportsReset() } }.getOrNull()
            if (can == null) return@async ResetOutcome.FAILED // the core thread did not answer; nothing was touched
            if (!can) return@async ResetOutcome.UNSUPPORTED
            // 2) the in-game save first: a reset never runs over an unwritten SAV
            if (GameResetProbe.failSav || !runCatching { flushSav() }.getOrDefault(false)) return@async ResetOutcome.SAV_FAILED
            // 3) the core's own reset, the stored SAV back in, rewind emptied, one frame of the fresh start drawn.
            //    `started` tells a refusal (state still valid) from a failure after the core began to reset (unknown).
            var started = false
            val rc: Int? = try {
                runtime.onCore { s ->
                    val r = if (GameResetProbe.failCore) CoreResult.INVALID else { started = true; s.reset() }
                    if (r == CoreResult.OK) {
                        GameResetProbe.coreResets.incrementAndGet()
                        if (GameResetProbe.failAfterReset) error("probe: SAV not taken back after reset")
                        data.sav.read()?.let { bytes -> check(loadStoredSav(s, bytes) == CoreResult.OK) { "SAV not taken back after reset" } }
                        runtime.rewind?.clear()
                        check(s.runFrame(xyz.goosegba.arc.engine.api.InputState()) == CoreResult.OK) { "reset frame failed" }
                    }
                    r
                }
            } catch (e: Throwable) {
                android.util.Log.w("GA-reset", "reset error (started=$started): $e")
                if (started) null else CoreResult.INVALID
            }
            when {
                rc == CoreResult.OK -> {
                    resumedFromContinue = false
                    // 4) only now: the undo copy ends and the continue point becomes the fresh start (written over the
                    //    old one); if that cannot be written the old one goes, so it is never read as the reset state
                    dropBeforeLoad()
                    if (canSaveStates && !runCatching { writeResume() }.getOrDefault(false) &&
                        heldResume == null && !rejectedResume && !keepResumeFile
                    ) withContext(ioDispatcher) { data.resume.delete() }
                    ResetOutcome.OK
                }
                // the block never reached the core's reset (refused, or the core thread was gone): nothing changed
                !started -> if (rc == CoreResult.UNSUPPORTED) ResetOutcome.UNSUPPORTED else ResetOutcome.FAILED
                // the bridge refused before calling the core: nothing changed
                rc == CoreResult.UNSUPPORTED -> ResetOutcome.UNSUPPORTED
                // the reset began and did not finish cleanly: what the core holds now cannot be confirmed
                else -> { coreStateUnknown = true; pendingSav.set(null); ResetOutcome.UNKNOWN }
            }
        } finally { GameResetProbe.running.decrementAndGet() }
    }.await()

    /**
     * D-104: after a reset, is the old continue point possibly still in the public folder? True when this game's continue
     * point has a public copy that is not yet in step with the new one (sync pending or failed, no folder grant). A
     * reinstall restored from the public folder before it catches up could bring back the continue point from before the
     * reset, so the screen says so. Waits up to [waitMs] for queued copies first; false when there is no public folder.
     */
    suspend fun continuePointSyncRisk(waitMs: Long = 1500): Boolean = withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (GameResetProbe.syncRisk) return@withContext true
        if (!canSaveStates) return@withContext false
        runCatching {
            val hub = xyz.goosegba.arc.core.data.storage.StorageHub
            val path = hub.core.mappings.publicPath(data.resume.file) ?: return@runCatching false
            hub.flush(waitMs)
            val r = hub.core.engine.record(path) ?: return@runCatching false
            val risk = r.state != xyz.goosegba.arc.core.storage.SyncState.SYNCED && r.publicSha != null
            if (risk) android.util.Log.i("GA-reset", "sync risk: $path state=${r.state} public=${r.publicSha != null} grant=${hub.refreshStatus()} error=${r.error}")
            risk
        }.getOrDefault(false)
    }

    // ---- rewind (F-SPD-05) ----------------------------------------------------------------------------

    /**
     * Called again on every running ⇄ paused change of the game screen. M4-BUG-01 (D-124): it made a new recorder each
     * time, so opening the menu or a pause threw the whole rewind history away. An existing recorder is now kept;
     * switching rewind off still drops it (and its memory).
     */
    fun setRewind(enabled: Boolean, availableMemory: Long) {
        if (!enabled || !canSaveStates) { runtime.rewind = null; return }
        if (runtime.rewind == null) runtime.rewind = RewindRecorder(RewindPolicy(availableMemory, heapMaxBytes = Runtime.getRuntime().maxMemory(), capBytes = RewindPolicy.APP_CAP_BYTES))
    }

    suspend fun rewind(seconds: Int): SaveEvent {
        val rec = runtime.rewind ?: return SaveEvent.Unsupported
        keepSavBeforeStateLoad()?.let { _events.value = it; return it }
        val r = runtime.onCore { s -> rec.rewind(s, seconds) }
        val ev = when (r) {
            is RewindBuffer.Result.Ok -> SaveEvent.Rewound(r.wentBackMillis)
            RewindBuffer.Result.NotEnoughHistory -> SaveEvent.RewindTooShort
            RewindBuffer.Result.Rejected, null -> SaveEvent.LoadFailed(StateProblem.UNSUPPORTED_FORMAT)
        }
        _events.value = ev
        return ev
    }

    // ---- cheats (D-124 M-5) -----------------------------------------------------------------------------

    /** Default editor format. Each stored entry has its own format. */
    val cheatKind: Kind? get() = when (platform.filterGroup) {
        Platform.FC -> Kind.FC_GAME_GENIE.takeIf { CoreCapability.CHEATS in runtime.capabilities }
        Platform.NDS -> Kind.NDS_AR
        Platform.GBA -> Kind.GBA_AUTO
        Platform.GB, Platform.GBC -> Kind.GB_GAMESHARK
        else -> null
    }

    private val Kind.nativeFormat: Int get() = when (this) {
        Kind.FC_GAME_GENIE -> CheatFormat.FC_GAME_GENIE
        Kind.FC_RAW -> CheatFormat.FC_RAW
        Kind.NDS_AR -> CheatFormat.NDS_AR
        Kind.GBA_RAW -> CheatFormat.GBA_RAW
        Kind.GB_GAMESHARK -> CheatFormat.GB_GAMESHARK
        Kind.GBA_CB -> CheatFormat.GBA_CB
        Kind.GBA_AUTO -> CheatFormat.GBA_AUTO
        Kind.GBA_V12 -> CheatFormat.GBA_V12
        Kind.GBA_V3 -> CheatFormat.GBA_V3
        Kind.GBA_GS_V12 -> CheatFormat.GBA_GS_V12
        Kind.GBA_GS_V12_RAW -> CheatFormat.GBA_GS_V12_RAW
        Kind.GBA_AR_V3 -> CheatFormat.GBA_AR_V3
        Kind.GBA_AR_V3_RAW -> CheatFormat.GBA_AR_V3_RAW
    }

    suspend fun checkCheat(program: CheatLines.Check.Ok): Boolean =
        runtime.onCore { it.checkCheat(program.lines.joinToString("\n"), program.kind.nativeFormat) } == CoreResult.OK

    /** Result of the last apply per cheat index ([CoreResult]); empty when the core has no cheats. */
    private val _cheatStatus = MutableStateFlow<Map<Int, Int>>(emptyMap())
    val cheatStatus: StateFlow<Map<Int, Int>> = _cheatStatus.asStateFlow()
    internal val cheatEdits = CheatEdits(scope, ioDispatcher, data.cheats) { list ->
        runtime.onCore { s -> applyCheatsOn(s, list) }
    }

    /** Core thread: removes every cheat and sets the stored ones again (enabled or not), checked line by line first. */
    private fun applyCheatsOn(s: xyz.goosegba.arc.engine.api.CoreSession, list: List<xyz.goosegba.arc.core.gamedata.Cheat>) {
        if (CoreCapability.CHEATS !in s.info.capabilities) { _cheatStatus.value = emptyMap(); return }
        s.clearCheats()
        val st = HashMap<Int, Int>()
        list.forEachIndexed { i, c ->
            val kind = cheatKind?.let { CheatLines.storedKind(it, c) }
            val chk = kind?.let { CheatLines.check(it, c.code) }
            st[i] = if (i >= CHEAT_SLOTS || chk !is CheatLines.Check.Ok) CoreResult.INVALID
            else s.setCheat(i, c.enabled, chk.lines.joinToString("\n"), chk.kind.nativeFormat)
        }
        if (list.isNotEmpty()) android.util.Log.i("GA-cheat", "applied ${list.size} cheat(s): $st")
        _cheatStatus.value = st
    }

    /** After the stored list changed (added, edited, switched, deleted): set the core's cheats again. */
    suspend fun applyCheats() {
        // Keep the current rows and core slots on a failed reload.
        val list = try {
            withContext(ioDispatcher) { data.cheats.list() }
        } catch (_: java.io.IOException) {
            return
        } catch (_: SecurityException) {
            return
        }
        cheatEdits.loaded(list)
        runtime.onCore { s -> applyCheatsOn(s, list) }
    }

    // ---- memory (F-CHT-03) ------------------------------------------------------------------------------

    /**
     * Searchable memory. A real core exposes the game's work RAM; MockCore only exposes its 8 KiB test
     * "save RAM" region, which is what the development build searches (clearly labelled).
     */
    suspend fun readSearchMemory(): ByteArray? = runtime.onCore { s -> CheatSearch.read(platform, s) }

    fun close() {
        scope.cancel()
        io.shutdown()
    }

    /** A cancelled coroutine can still be inside a blocking atomic rename. Keep the write gate until it exits. */
    internal suspend fun closeAndDrain() {
        close()
        if (!io.isTerminated) withContext(Dispatchers.IO) {
            io.awaitTermination(Long.MAX_VALUE, java.util.concurrent.TimeUnit.NANOSECONDS)
        }
    }
}

/** D-133: ids of cores whose save states carry (and on load replace) the cartridge save memory. */
internal val STATE_CARRIES_SAV = setOf("melonds", "fc")

/** Device-test hooks (never set by the app). P6 §8.3: hold a load "in progress" long enough to send backs at it. */
object SessionProbe { @Volatile var loadDelayMs = 0L }
