// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import xyz.goosegba.arc.core.model.Platform
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** A preview is tied to the exact source, target, and pre-existing progress. */
data class SavePreview(
    val item: IncomingSave, val gameId: String, val title: String, val core: String,
    val before: List<String>, val owner: String?, val slot: Int, val size: Int, val outputHash: String,
    val note: SavImport.Note? = null,
) {
    val replacing get() = slot < 0 && (before.first().isNotEmpty() || before.last().isNotEmpty())
}
data class UndoSave(val id: String, val gameId: String, val title: String, val name: String, val slot: Int, val created: Long, val interrupted: Boolean = false)

class SaveMigrator(private val root: File, private val gameRoot: File, private val faults: FaultInjector = FaultInjector.None) {
    val inbox = SaveInbox(root)
    private val history = File(root,"history")

    private fun digest(f: File): String {
        if (!f.exists()) return ""
        needTransfer(f.isFile && f.length() <= StateContainer.MAX_BYTES,TransferIssue.CORRUPT)
        val hash = MessageDigest.getInstance("SHA-256")
        f.inputStream().buffered().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n<0) break
                hash.update(buf,0,n)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    private fun store(id: String): GameDataStore {
        needTransfer(id.matches(Regex("[a-f0-9]{64}")),TransferIssue.ROM)
        return GameDataStore(gameRoot,id,faults)
    }

    private fun paths(d: GameDataStore, slot: Int): List<File> {
        if (slot == -1) return listOf(d.sav.file, File(d.dir,"sav/game.sav.size"), d.resume.file)
        needTransfer(slot in 1 until SlotStore.COUNT,TransferIssue.SLOT)
        return listOf(File(d.dir,"states/slot-$slot.gadevstate"), File(d.dir,"states/slot-$slot.prev"))
    }

    private fun rtc(bytes: ByteArray, platform: Platform): Boolean {
        fun u(i: Int) = bytes[i].toInt() and 255
        fun bcd(i: Int): Int {
            val a = u(i) ushr 4
            val b = u(i) and 15
            return if (a<10 && b<10) a*10+b else -1
        }
        // mGBA GBASavedataRTCBuffer and GBMBCRTCSaveBuffer (little endian).
        return when (platform.filterGroup) {
            Platform.GBA -> bytes.size == 16 && bcd(0)>=0 && bcd(1) in 1..12 && bcd(2) in 1..31 &&
                u(3)<=6 && bcd(4) in 0..23 && bcd(5) in 0..59 && bcd(6) in 0..59
            Platform.GB,Platform.GBC -> bytes.size == 48 && (0 until 40).all { it%4 == 0 || u(it)==0 } &&
                listOf(0,20).all { u(it)<60 && u(it+4)<60 && u(it+8)<24 && u(it+16) and 0x3e == 0 }
            else -> false
        }
    }

    private fun battery(d: GameDataStore, target: MigrationGame, item: IncomingSave, bytes: ByteArray): SavImport.Ok {
        val p = target.game.platform.filterGroup
        val oldSize = d.importSavSize(target.coreId, p==Platform.NDS)
        val size = if (p==Platform.GBA) d.saveTypes.current().bytes ?: oldSize else oldSize
        if (item.kind == TransferKind.RTC) {
            val old = d.sav.read() ?: throw TransferFailure(TransferIssue.RTC)
            val chip = Integer.highestOneBit(old.size)
            // Attach only to a known clock-equipped image; never guess or overwrite RAM with a clock.
            needTransfer(rtc(bytes,p) && chip>=512 && old.size == chip + bytes.size,TransferIssue.RTC)
            return SavImport.Ok(old.copyOf(chip)+bytes)
        }
        if (item.kind==TransferKind.DSV) needTransfer(p==Platform.NDS,TransferIssue.ROM)
        if (size != null) needTransfer(size in 512..SavRules.MAX_SAV_BYTES.toInt(),TransferIssue.SIZE)
        val result = when (p) {
            Platform.NDS -> SavRules.importNdsBytes(bytes,size)
            Platform.FC -> SavRules.importFcBytes(bytes,size)
            Platform.GB,Platform.GBC,Platform.GBA -> {
                val chip = Integer.highestOneBit(bytes.size)
                val limit = if (target.game.platform==Platform.GBA_EXTENDED) 512*1024 else 128*1024
                needTransfer(chip<=limit,TransferIssue.SIZE)
                val targetChip = size?.let { Integer.highestOneBit(it) } ?: chip
                val base = SavRules.importBytes(bytes.copyOf(chip),targetChip)
                if (bytes.size == chip) base else {
                    val tail = bytes.copyOfRange(chip,bytes.size)
                    needTransfer(rtc(tail,p) && targetChip == chip, TransferIssue.RTC)
                    SavImport.Ok(bytes)
                }
            }
            else -> throw TransferFailure(TransferIssue.CORE)
        }
        if (result !is SavImport.Ok) throw TransferFailure(if (p==Platform.FC && size==null) TransferIssue.CORE else TransferIssue.SIZE)
        return result
    }

    private data class Prepared(val preview: SavePreview, val bytes: ByteArray)
    private fun prepare(item: IncomingSave, target: MigrationGame): Prepared {
        val game = target.game
        val core = target.coreId?.takeIf { it.isNotBlank() } ?: throw TransferFailure(TransferIssue.CORE)
        needTransfer(!game.isDemo && (item.rom==null || item.rom==game.id),TransferIssue.ROM)
        val d = store(game.id)
        val source = inbox.read(item)
        val owner = d.prefs[PrefsStore.SAV_CORE]
        var slot = -1
        var note: SavImport.Note? = null
        val bytes = if (item.kind == TransferKind.STATE) {
            val state = (StateContainer.decode(source) as? StateDecode.Ok)?.file ?: throw TransferFailure(TransferIssue.CORRUPT)
            val stamp = target.stamp ?: throw TransferFailure(TransferIssue.CORE)
            needTransfer(!stamp.isTestCore && stamp.id == core &&
                SaveRecognition.compatibleSnapshot(state,game.id,game.platform,stamp),TransferIssue.CORE)
            slot = (1 until SlotStore.COUNT).firstOrNull { paths(d,it).none(File::exists) }
                ?: throw TransferFailure(TransferIssue.SLOT)
            // New id derived from the source and slot; never replace another snapshot's vault metadata.
            val id = "s-" + sha256((item.key + ":" + slot).toByteArray()).take(24)
            needTransfer(d.vault.entry(id)==null && d.slots.headers().none { it.stableId==id },TransferIssue.LOCKED)
            StateContainer.encode(state.copy(header=state.header.copy(kind=SaveKind.SAVE_STATE,slot=slot,saveId=id)))
        } else {
            needTransfer(!d.sav.exists() || owner==core, TransferIssue.OWNER)
            val converted = battery(d,target,item,source)
            note = converted.note
            converted.data
        }
        val before = paths(d,slot).map(::digest)
        val hash = sha256(bytes)
        needTransfer(before.first()!=hash,TransferIssue.SAME)
        return Prepared(SavePreview(item,game.id,game.title,core,before,owner,slot,bytes.size,hash,note),bytes)
    }

    fun preview(item: IncomingSave, target: MigrationGame): SavePreview = prepare(item,target).preview

    /** Call only with the preview the user explicitly accepted. Old data is verified on disk before the first write. */
    fun apply(confirmed: SavePreview, target: MigrationGame): UndoSave = synchronized(lock) {
        val (plan, bytes) = prepare(confirmed.item,target)
        needTransfer(plan==confirmed,TransferIssue.CHANGED)
        val d = store(plan.gameId)
        val files = paths(d,plan.slot)
        val item = plan.item
        val ticket = UndoSave(UUID.randomUUID().toString(),plan.gameId,plan.title,item.name,plan.slot,System.currentTimeMillis())
        val dir = File(history,ticket.id)
        val record = mutableMapOf("game" to ticket.gameId, "title" to ticket.title,"item" to item.key,
            "name" to item.name,"slot" to ticket.slot.toString(),"time" to ticket.created.toString(),
            "owner" to plan.owner.orEmpty(),"core" to plan.core)
        files.forEachIndexed { i,f ->
            record["from$i"]=plan.before[i]
            record["to$i"]=if (i==0) plan.outputHash else ""
            if (plan.before[i].isNotEmpty()) {
                val saved = File(dir,"original-$i")
                AtomicFiles.write(saved,f.readBytes(),faults)
                needTransfer(digest(saved)==plan.before[i],TransferIssue.CHANGED)
            }
        }
        // Preserve known chip size where the file did not change it.
        if (ticket.slot<0 && d.sav.reportedSize()==bytes.size) record["to1"]=plan.before[1]
        if (ticket.slot<0 && d.backups.create(d.sav.read(),BackupSource.BEFORE_IMPORT) is BackupResult.Failed)
            throw TransferFailure(TransferIssue.IO)
        needTransfer(files.map(::digest)==plan.before,TransferIssue.CHANGED)
        val journal = File(dir,"receipt")
        AtomicFiles.write(journal,KeyValue.encode(record),faults)
        try {
            if (ticket.slot<0) {
                if (plan.owner!=plan.core) d.prefs.set(PrefsStore.SAV_CORE,plan.core)
                d.sav.write(bytes)
                if (record["to1"]=="") removeTransferFile(files[1])
                removeTransferFile(files.last())
            } else {
                needTransfer(d.slots.importEmpty(ticket.slot,bytes) is SlotImport.Ok,TransferIssue.IO)
            }
            needTransfer(files.indices.all { digest(files[it])==record["to$it"] },TransferIssue.CORRUPT)
            inbox.retain(item,true)
            AtomicFiles.write(File(dir,"committed"),byteArrayOf(1),faults)
        } catch (e: Exception) {
            // If rollback itself fails the receipt stays available for manual recovery.
            try { restore(ticket,dir,record) } catch (restore: Exception) { e.addSuppressed(restore) }
            throw e
        }
        ticket
    }

    fun history(): List<UndoSave> = history.listFiles().orEmpty().mapNotNull { dir ->
        val receipt = File(dir,"receipt")
        if (!receipt.isFile) return@mapNotNull null
        val r = KeyValue.decode(receipt.readBytes())
        UndoSave(dir.name,r.getValue("game"),r.getValue("title"),r.getValue("name"),
            r.getValue("slot").toInt(),r.getValue("time").toLong(),!File(dir,"committed").isFile)
    }.sortedByDescending { it.created }

    fun undo(ticket: UndoSave) = synchronized(lock) {
        needTransfer(ticket in history(),TransferIssue.CHANGED)
        val dir = File(history,ticket.id)
        val record = KeyValue.decode(File(dir,"receipt").readBytes())
        val d = store(ticket.gameId)
        if (!ticket.interrupted) {
            // A successful import may only be undone while its complete post-image is still active.
            paths(d,ticket.slot).forEachIndexed { i,f ->
                needTransfer(digest(f)==record.getValue("to$i"),TransferIssue.CHANGED)
            }
            if (ticket.slot<0) needTransfer(d.prefs[PrefsStore.SAV_CORE]==record["core"],TransferIssue.CHANGED)
        }
        restore(ticket,dir,record)
    }

    private fun restore(ticket: UndoSave, dir: File, record: Map<String,String>) {
        val d = store(ticket.gameId)
        val files = paths(d,ticket.slot)
        if (ticket.slot>=0) needTransfer(!d.slots.isLocked(ticket.slot),TransferIssue.LOCKED)
        val oldOwner = record["owner"]?.ifEmpty { null }
        if (ticket.slot<0) needTransfer(d.prefs[PrefsStore.SAV_CORE] in listOf(oldOwner,record["core"]),TransferIssue.CHANGED)
        // Check all files before restoring any. Never erase progress made after import or a newer continue point.
        files.forEachIndexed { i,f ->
            val old = record.getValue("from$i")
            needTransfer(digest(f) in listOf(old,record.getValue("to$i")), TransferIssue.CHANGED)
            if (old.isNotEmpty()) needTransfer(digest(File(dir,"original-$i"))==old,TransferIssue.CORRUPT)
        }
        // A power interruption in the middle of rollback leaves a recoverable, mixed pre/post image.
        removeTransferFile(File(dir,"committed"))
        files.forEachIndexed { i,f ->
            val old = record.getValue("from$i")
            if (digest(f)!=old) {
                if (old.isEmpty()) removeTransferFile(f) else AtomicFiles.write(f,File(dir,"original-$i").readBytes())
            }
        }
        if (ticket.slot<0 && d.prefs[PrefsStore.SAV_CORE]!=oldOwner) d.prefs.set(PrefsStore.SAV_CORE,oldOwner)
        val key = record.getValue("item")
        if (key.matches(Regex("[a-f0-9]{64}"))) removeTransferFile(File(root,"inbox/$key.kept"))
        removeTransferFile(File(dir,"receipt"))
        files.indices.forEach { File(dir,"original-$it").delete() }
        dir.delete()
    }

    private companion object { val lock = Any() }
}
