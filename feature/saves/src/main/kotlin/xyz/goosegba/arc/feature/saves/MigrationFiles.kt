// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.saves

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import xyz.goosegba.arc.core.backup.BackupReader
import xyz.goosegba.arc.core.backup.Category
import xyz.goosegba.arc.core.backup.ReadResult
import xyz.goosegba.arc.core.data.backup.BackupHub
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.gamedata.*
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.ArrayDeque

/** Only the explicit picker grant is read. Provider paths and ZIP entry names never become disk paths. */
internal class MigrationFiles(private val context: Context) {
    private val prefs = context.getSharedPreferences("migration", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    val store = SaveMigrator(File(context.filesDir,"migration"),gameDataRoot(context))
    val directory get() = prefs.getString("tree",null)?.let(Uri::parse)

    fun forget() {
        // The same read grant may be in use by the ROM library. Forget the scan preference only.
        prefs.edit().remove("tree").apply()
    }

    fun game(g: Game): MigrationGame {
        val core = StorageHub.gameRef(g.id)?.takeUnless { it.coreTestOnly }?.coreId?.takeUnless { it.isBlank() }
        val size = gameData(context,g.id).importSavSize(core,g.platform==Platform.NDS)
        return MigrationGame(g,size,core,BackupHub.currentInstallCore(g.platform))
    }

    fun name(uri: Uri): String = resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "?"

    private fun fullBackup(source: InputStream, scan: SaveScan) {
        val dir = File(context.cacheDir,"save-scan-"+UUID.randomUUID())
        val verified = BackupReader.stage(source,dir)
        if (verified !is ReadResult.Ok) throw TransferFailure(TransferIssue.CORRUPT)
        val staged = verified.staged
        try {
            val games = staged.manifest.games.associateBy { it.contentId }
            for (entry in staged.manifest.files) {
                if (entry.category !in listOf(Category.GAME_SAV,Category.SAV_BACKUPS,Category.SAVE_STATES,Category.RESUME) ||
                    !SaveRecognition.supports(entry.path)) continue
                val g = games[entry.contentId]
                if (g==null || g.testCore) {
                    scan.failure(entry.path,TransferFailure(TransferIssue.CORE))
                    continue
                }
                (staged.file(entry.path) ?: throw IOException()).inputStream().use { scan.single(entry.path,it,g.contentId) }
            }
        } finally { staged.discard() }
    }

    fun document(uri: Uri, label: String, scan: SaveScan) {
        val input = resolver.openInputStream(uri) ?: throw IOException()
        input.buffered().use {
            val ext = label.substringAfterLast('.', "").lowercase()
            it.mark(4)
            val zipped = it.read()==80 && it.read()==75 && it.read()==3 && it.read()==4
            it.reset()
            when {
                ext=="gabackup" -> fullBackup(it,scan)
                ext=="zip" || zipped && ext in setOf("bak","backup") -> scan.archive(it)
                else -> scan.single(label,it)
            }
        }
    }

    fun folder(uri: Uri, scan: SaveScan) {
        val persist = runCatching { resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess
        if (persist) prefs.edit().putString("tree",uri.toString()).apply() else forget()
        val pending = ArrayDeque<Pair<String,String>>()
        pending.add(DocumentsContract.getTreeDocumentId(uri) to "")
        val visited = HashSet<String>()
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE)
        while (pending.isNotEmpty()) {
            val (parent,path) = pending.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri,parent)
            val cursor = resolver.query(children,columns,null,null,null) ?: throw IOException()
            cursor.use {
                while (it.moveToNext()) {
                    val id = it.getString(0) ?: continue
                    if (!visited.add(id)) continue
                    if (visited.size>4096) throw TransferFailure(TransferIssue.LIMIT)
                    val label = path + (it.getString(1) ?: continue)
                    if (label.length>1024) throw TransferFailure(TransferIssue.LIMIT)
                    if (it.getString(2)==Document.MIME_TYPE_DIR) {
                        pending.add(id to "$label/")
                    } else if (SaveRecognition.supports(label) || label.substringAfterLast('.').lowercase() in setOf("gabackup","zip","backup")) {
                        try { document(DocumentsContract.buildDocumentUriUsingTree(uri,id),label,scan) }
                        catch (e: Exception) {
                            if (e is TransferFailure && e.issue==TransferIssue.LIMIT) throw e
                            scan.failure(label,e)
                        }
                    }
                }
            }
        }
    }
}
