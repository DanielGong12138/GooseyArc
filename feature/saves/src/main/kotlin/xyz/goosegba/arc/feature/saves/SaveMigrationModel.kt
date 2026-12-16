// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.saves

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import xyz.goosegba.arc.core.backup.Category
import xyz.goosegba.arc.core.data.backup.BackupHub
import xyz.goosegba.arc.core.data.backup.BackupOutcome
import xyz.goosegba.arc.core.gamedata.*
import xyz.goosegba.arc.core.model.Game

internal data class ReviewRow(val file: IncomingSave, val suggestion: MigrationGame?)
internal data class MigrationState(
    val games: List<MigrationGame> = emptyList(),
    val rows: List<ReviewRow> = emptyList(),
    val history: List<UndoSave> = emptyList(),
    val plans: List<SavePreview> = emptyList(),
    val busy: Boolean = false, val linked: Boolean = false,
    val notice: String = "", val problems: List<String> = emptyList(),
)

private fun TransferIssue.text() = when (this) {
    TransferIssue.FORMAT -> R.string.mg_format
    TransferIssue.SIZE -> R.string.mg_size
    TransferIssue.EMPTY -> R.string.mg_empty
    TransferIssue.CORRUPT -> R.string.mg_corrupt
    TransferIssue.CORE -> R.string.mg_core
    TransferIssue.SLOT -> R.string.mg_slot_full
    TransferIssue.RTC -> R.string.mg_rtc
    TransferIssue.ROM -> R.string.mg_rom
    TransferIssue.CHANGED -> R.string.mg_changed
    TransferIssue.OWNER -> R.string.mg_owner
    TransferIssue.NO_SPACE -> R.string.mg_space
    TransferIssue.IO -> R.string.mg_io
    TransferIssue.LIMIT -> R.string.mg_limit
    TransferIssue.ZIP -> R.string.mg_badzip
    TransferIssue.SAME -> R.string.mg_same
    TransferIssue.LOCKED -> R.string.mg_locked
    TransferIssue.BUSY -> R.string.mg_running
}

internal class SaveMigrationModel(private val context: Context) : ViewModel() {
    private val access = MigrationFiles(context)
    private val store = access.store
    private val mutable = MutableStateFlow(MigrationState())
    val state = mutable.asStateFlow()
    private var started = false
    @Volatile private var library = emptyList<Game>()

    private fun text(id: Int, vararg args: Any) = context.getString(id,*args)
    private fun error(e: Exception): String {
        if (e is CancellationException) throw e
        return text(when {
            e is TransferFailure -> e.issue.text()
            isNoSpace(e) -> R.string.mg_space
            else -> R.string.mg_io
        })
    }
    private fun runTask(block: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy=true,notice="",problems=emptyList(),plans=emptyList()) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                try { block() } catch (e: Exception) { mutable.update { it.copy(notice=error(e)) } }
                val games = library.map(access::game)
                val index = SaveRecognition.Index(games)
                val rows = store.inbox.list().map { ReviewRow(it,index.best(it)) }
                val history = store.history()
                mutable.update { it.copy(games=games,rows=rows,history=history,linked=access.directory!=null) }
            } catch (e: Exception) { mutable.update { it.copy(notice=error(e)) } }
            finally { mutable.update { it.copy(busy=false) } }
        }
    }

    fun load(games: List<Game>) {
        library = games.filterNot { it.isDemo }
        val auto = if (!started) access.directory else null
        started = true
        if (auto!=null) scan(tree=auto) else runTask {}
    }

    fun scan(uris: List<Uri> = emptyList(), tree: Uri? = null) = runTask {
        val scan = SaveScan(store.inbox)
        if (tree!=null) {
            try { access.folder(tree,scan) }
            catch (e: Exception) { scan.failure("",e) }
        } else for (uri in uris) {
            currentCoroutineContext().ensureActive()
            var name = "?"
            try { name = access.name(uri); access.document(uri,name,scan) }
            catch (e: Exception) {
                scan.failure(name,e)
                if (e is TransferFailure && e.issue==TransferIssue.LIMIT) break
            }
        }
        mutable.update { it.copy(notice=if (scan.added>0) text(R.string.mg_ready,scan.added) else text(R.string.mg_empty_list),
            problems=scan.errors.map { (file,why) -> "$file  "+text(why.text()) }) }
    }
    fun rescan() { access.directory?.let { scan(tree=it) } }
    fun forget() = runTask { access.forget() }
    fun retain(item: IncomingSave) = runTask {
        store.inbox.retain(item,!item.archived)
        if (!item.archived) mutable.update { it.copy(notice=text(R.string.mg_retained)) }
    }

    fun preview(chosen: List<Pair<IncomingSave,MigrationGame>>) = runTask {
        val grouped = chosen.groupBy { it.second.game.id }
        val plans = mutableListOf<SavePreview>()
        val errors = mutableListOf<String>()
        for ((file,target) in chosen) {
            currentCoroutineContext().ensureActive()
            if (grouped.getValue(target.game.id).size>1) {
                errors.add(file.name+"  "+text(R.string.mg_conflict))
                continue
            }
            SaveWriteGate.await(target.game.id)
            try { plans.add(store.preview(file,access.game(target.game))) }
            catch (e: Exception) { errors.add(file.name+"  "+error(e)) }
        }
        mutable.update { it.copy(plans=plans,problems=errors) }
    }

    fun dismiss() = mutable.update { it.copy(plans=emptyList()) }

    private suspend fun locked(operation: suspend () -> Unit) {
        if (!BackupHub.dataLock.tryLock()) throw TransferFailure(TransferIssue.BUSY)
        try { SaveWriteGate.awaitAll(); operation() } finally { BackupHub.dataLock.unlock() }
    }

    fun confirm(plans: List<SavePreview>) {
        if (plans.isEmpty() || plans!=mutable.value.plans) return
        val skipped = mutable.value.problems
        runTask {
            val errors = skipped.toMutableList()
            var count = 0
            locked {
                for (plan in plans) {
                    currentCoroutineContext().ensureActive()
                    val target = library.firstOrNull { it.id==plan.gameId }
                    if (target == null) { errors.add(plan.item.name+"  "+text(R.string.mg_rom)); continue }
                    val done = SaveWriteGate.begin(target.id)
                    try { store.apply(plan,access.game(target)); count++ }
                    catch (e: Exception) { errors.add(plan.item.name+"  "+error(e)); if (isNoSpace(e)) break }
                    finally { done() }
                }
            }
            mutable.update { it.copy(notice=text(R.string.mg_done,count),problems=errors) }
        }
    }
    fun undo(ticket: UndoSave) = runTask {
        locked {
            val done = SaveWriteGate.begin(ticket.gameId)
            try { store.undo(ticket) } finally { done() }
        }
        mutable.update { it.copy(notice=text(R.string.mg_undone)) }
    }

    fun backup(uri: Uri) = runTask {
        SaveWriteGate.awaitAll()
        when (val result=BackupHub.create(Category.selectable.toSet(),uri)) {
            is BackupOutcome.Done -> mutable.update { it.copy(notice=text(R.string.mg_backup_ok),problems=result.skipped) }
            is BackupOutcome.Failed -> mutable.update { it.copy(notice=text(R.string.mg_io)+" · "+result.reason.name) }
        }
    }

    fun export(uri: Uri, originals: Boolean) = runTask {
        locked {
            val resolver = context.contentResolver
            val written = MessageDigest.getInstance("SHA-256")
            val read = MessageDigest.getInstance("SHA-256")
            val destination = resolver.openOutputStream(uri,"wt") ?: throw IOException()
            val count = DigestOutputStream(destination,written).use {
                store.inbox.export(it,library,gameDataRoot(context),originals)
            }
            val source = resolver.openInputStream(uri) ?: throw IOException()
            DigestInputStream(source,read).use { stream ->
                val buffer=ByteArray(65536)
                while (stream.read(buffer)>=0) currentCoroutineContext().ensureActive()
            }
            if (!read.digest().contentEquals(written.digest())) throw TransferFailure(TransferIssue.CORRUPT)
            mutable.update { it.copy(notice=if (count==0) text(R.string.mg_empty_list) else text(R.string.mg_saved,count)) }
        }
    }
}
