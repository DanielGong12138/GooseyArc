// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.data.GameRepository
import xyz.goosegba.arc.core.data.ImportReport
import xyz.goosegba.arc.core.data.RomImporter
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.LibraryEngine
import xyz.goosegba.arc.core.model.LibraryItem
import xyz.goosegba.arc.core.model.LibraryQuery
import xyz.goosegba.arc.core.model.LibraryResult
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreSelection

data class LibraryUiState(
    val loaded: Boolean = false,
    val all: List<Game> = emptyList(),
    val query: LibraryQuery = LibraryQuery(),
    val result: LibraryResult = LibraryResult(emptyList(), 0, 0, 0),
    val lastGame: Game? = null,
    val recent: List<Game> = emptyList(),
)

/** Short in-app hint (string resource + optional number). */
data class Hint(val res: Int, val n: Int? = null, val id: Long = System.nanoTime())

/** Import progress / result (F-IMP-07). */
data class ImportUi(val progress: Pair<Int, Int>? = null, val report: ImportReport? = null, val nothingChosen: Boolean = false)

class LibraryViewModel(
    private val repo: GameRepository,
    private val settings: SettingsStore,
    private val registry: CoreRegistry,
) : ViewModel() {

    /** Search text is kept in the ViewModel so it survives rotation (F-LIB-01) but is not persisted. */
    private val search = MutableStateFlow("")

    val fcEnabled = registry.fcEnabled
    val state: StateFlow<LibraryUiState> = combine(repo.games, settings.libraryQuery, search) { stored, q, s ->
        val games = if (fcEnabled) stored else stored.filterNot { it.platform == Platform.FC }
        val query = q.copy(search = s, platform = q.platform?.takeUnless { it == Platform.FC && !fcEnabled })
        val (last, recent) = LibraryEngine.recent(games)
        LibraryUiState(true, games, query, LibraryEngine.apply(games, query), last, recent)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    private val _import = MutableStateFlow(ImportUi())
    val import: StateFlow<ImportUi> = _import.asStateFlow()

    private val _hint = MutableStateFlow<Hint?>(null)
    val hint: StateFlow<Hint?> = _hint.asStateFlow()

    /** Multi-select (F-LIB-14, S02-15): null = off; otherwise the ticked game ids (a series = all its members). */
    private val _selection = MutableStateFlow<Set<String>?>(null)
    val selection: StateFlow<Set<String>?> = _selection.asStateFlow()

    init {
        // F-IMP-02: rescan remembered folders in the background on start.
        viewModelScope.launch {
            val n = runCatching { repo.rescanRememberedFolders() }.getOrDefault(0)
            if (n > 0) _hint.value = Hint(R.string.imp_folder_found, n)
        }
    }

    fun setSearch(text: String) { search.value = text }

    fun updateQuery(transform: (LibraryQuery) -> LibraryQuery) {
        val next = transform(state.value.query)
        viewModelScope.launch { settings.saveLibraryQuery(next) }
    }

    fun toggleFavorite(g: Game) = viewModelScope.launch { repo.setFavorite(g.id, !g.favorite) }
    fun toggleSeries(g: Game) = viewModelScope.launch { repo.setExcludeFromSeries(g.id, !g.excludeFromSeries) }
    fun rename(g: Game, title: String) = viewModelScope.launch { repo.rename(g.id, title) }

    fun setCover(g: Game, image: Uri) = viewModelScope.launch {
        _hint.value = Hint(if (repo.setCustomCover(g.id, image)) R.string.cv_done else R.string.cv_bad)
    }

    fun resetCover(g: Game) = viewModelScope.launch {
        repo.resetCover(g.id)
        _hint.value = Hint(R.string.cv_reset_done)
    }

    fun remove(ids: Collection<String>) = viewModelScope.launch {
        repo.removeFromLibrary(ids)
        if (ids.size > 1) _hint.value = Hint(R.string.rm_done, ids.size)
    }

    fun clearHint() { _hint.value = null }
    fun showHint(res: Int) { _hint.value = Hint(res) }

    // ---- import (F-IMP-01 / F-IMP-02 / F-IMP-07)

    private var importJob: Job? = null

    fun importFiles(uris: List<Uri>) {
        if (uris.isEmpty()) { _import.value = ImportUi(nothingChosen = true); return }
        startImport(uris.size) { sink -> repo.importFiles(uris, { i, n -> _import.value = ImportUi(progress = i to n) }, sink) }
    }

    fun scanFolder(tree: Uri?) {
        if (tree == null) { _import.value = ImportUi(nothingChosen = true); return }
        startImport(0) { sink -> repo.scanFolder(tree, { i, n -> _import.value = ImportUi(progress = i to n) }, sink) }
    }

    private fun startImport(n: Int, block: suspend (RomImporter.ReportSink) -> ImportReport) {
        if (importJob?.isActive == true) return
        val sink = RomImporter.ReportSink()
        _import.value = ImportUi(progress = 0 to n)
        importJob = viewModelScope.launch {
            try {
                _import.value = ImportUi(report = block(sink))
            } catch (e: CancellationException) {
                // Games already added stay in the library; temporary files were cleaned by the importer.
                _import.value = ImportUi(report = sink.partial ?: ImportReport(0, emptyList(), emptyList(), emptyList(), cancelled = true))
                throw e
            }
        }
    }

    /** F-IMP-07 "导入在后台进行": the progress bar offers "取消". */
    fun cancelImport() { importJob?.cancel() }

    fun dismissImport() { _import.value = ImportUi() }

    // ---- multi-select (F-LIB-14)

    fun startSelect(preselect: Collection<String> = emptyList()) { _selection.value = preselect.toSet() }
    fun endSelect() { _selection.value = null }

    fun toggleSelect(item: LibraryItem) {
        val cur = _selection.value ?: return
        val ids = item.members.map { it.id }
        _selection.value = if (ids.all { it in cur }) cur - ids.toSet() else cur + ids
    }

    fun selectAll(items: List<LibraryItem>) {
        val all = items.flatMap { it.members.map { g -> g.id } }.toSet()
        val cur = _selection.value ?: return
        _selection.value = if (cur.containsAll(all) && all.isNotEmpty()) emptySet() else all
    }

    fun removeSelected() {
        val ids = _selection.value ?: return
        if (ids.isEmpty()) return
        remove(ids)
        _selection.value = null
    }

    fun seedDemo() = viewModelScope.launch { repo.seedDemo() }
    fun clearDemo() = viewModelScope.launch { repo.clearDemo() }

    /** Real selection through the core registry: with no approved core this is always Blocked. */
    fun canRun(g: Game): Boolean = registry.select(g.platform, g.sizeBytes) is CoreSelection.Selected
}
