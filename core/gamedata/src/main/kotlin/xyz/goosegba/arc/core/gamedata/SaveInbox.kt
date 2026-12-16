// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import xyz.goosegba.arc.core.model.Game
import java.io.*
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** SAF and archive names are labels only. Private paths use content digests. */
class SaveInbox(private val root: File) {
    private val incoming = File(root,"inbox")
    private fun manifest(key: String) = File(incoming, "$key.info")
    private fun blob(key: String) = File(incoming, "$key.bin")
    private fun kept(key: String) = File(incoming, "$key.kept")

    fun stage(name: String, bytes: ByteArray, rom: String? = null): IncomingSave {
        val save = SaveRecognition.identify(name,bytes,rom)
        incoming.mkdirs()
        val dest = blob(save.key)
        if (!dest.exists() || dest.length() != bytes.size.toLong() || sha256(dest.readBytes()) != save.digest) {
            needTransfer(incoming.usableSpace > bytes.size + 32L*1024*1024, TransferIssue.NO_SPACE)
            AtomicFiles.write(dest,bytes)
        }
        val metadata = KeyValue.encode(mapOf(
            "name" to save.name, "digest" to save.digest, "bytes" to save.bytes.toString(),
            "kind" to save.kind.name, "rom" to save.rom.orEmpty(), "platform" to save.platform?.name.orEmpty(),
        ))
        val index = manifest(save.key)
        if (!index.isFile || !index.readBytes().contentEquals(metadata)) AtomicFiles.write(index,metadata)
        return save.copy(archived = kept(save.key).isFile)
    }

    fun list(): List<IncomingSave> = incoming.listFiles().orEmpty().asSequence().filter { it.extension == "info" }
        .sortedByDescending { it.lastModified() }.mapNotNull { f ->
            val key = f.nameWithoutExtension
            val map = KeyValue.decode(f.readBytes())
            IncomingSave(key, map.getValue("name"), map.getValue("digest"), map.getValue("bytes").toInt(),
                TransferKind.valueOf(map.getValue("kind")), map["rom"]?.ifEmpty { null },
                map["platform"]?.takeIf { it.isNotEmpty() }?.let { xyz.goosegba.arc.core.model.Platform.valueOf(it) },
                kept(key).isFile)
        }.toList()

    fun read(file: IncomingSave): ByteArray {
        needTransfer(file.key.matches(Regex("[a-f0-9]{64}")),TransferIssue.CORRUPT)
        val path = blob(file.key)
        needTransfer(path.length() == file.bytes.toLong() && path.length() in 1..StateContainer.MAX_BYTES, TransferIssue.CORRUPT)
        return path.readBytes().also { needTransfer(sha256(it)==file.digest,TransferIssue.CORRUPT) }
    }

    fun retain(file: IncomingSave, keep: Boolean) {
        needTransfer(file.key.matches(Regex("[a-f0-9]{64}")),TransferIssue.CORRUPT)
        if (keep) AtomicFiles.write(kept(file.key),byteArrayOf(1))
        else removeTransferFile(kept(file.key))
    }

    /** Export active saves and archived originals without renaming or touching provider-owned files. */
    fun export(out: OutputStream, games: List<Game>, dataRoot: File, originals: Boolean): Int {
        var count = 0
        ZipOutputStream(out.buffered()).use { zip ->
            fun emit(path: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry(); count++
            }
            if (originals) {
                for (f in list()) {
                    val label = safeName(f.name.substringAfterLast('/'))
                    emit("Originals/" + f.key.take(20) + "/" + label, read(f))
                }
            } else {
                games.filterNot { it.isDemo }.forEach { g ->
                    if (!g.id.matches(Regex("[a-f0-9]{64}"))) return@forEach
                    val d = GameDataStore(dataRoot,g.id)
                    val prefix = g.platform.filterGroup.shortName + "/" + safeName(g.title).take(64) + "_" + g.id
                    d.sav.read()?.let { emit("$prefix/game.sav",it) }
                    for (n in 0 until SlotStore.COUNT) d.slots.exportBytes(n)?.let { emit("$prefix/slot-$n.gadevstate",it) }
                    if (d.resume.exists()) emit("$prefix/resume.gadevstate",d.resume.file.readBytes())
                }
            }
        }
        return count
    }

    private fun safeName(label: String) = label.replace(Regex("""[^\p{L}\p{N}_. -]"""),"_").trim('.',' ').ifEmpty { "save" }
}

internal fun removeTransferFile(file: File) {
    if (file.exists()) {
        needTransfer(file.isFile && file.delete(),TransferIssue.IO)
        DataEvents.changed(file)
    }
}

/** One budget per user selection, including ignored ZIP members. Never unpack an archive into the game tree. */
class SaveScan(private val inbox: SaveInbox) {
    private var remaining = 256L * 1024 * 1024
    private var count = 0
    private val keys = mutableSetOf<String>()
    val added: Int get() = keys.size
    val errors = mutableListOf<Pair<String,TransferIssue>>()

    fun failure(name: String, e: Exception) {
        val why = when {
            e is TransferFailure -> e.issue
            e is java.util.zip.ZipException -> TransferIssue.ZIP
            isNoSpace(e) -> TransferIssue.NO_SPACE
            else -> TransferIssue.IO
        }
        errors.add(name to why)
    }

    private fun read(input: InputStream, wanted: Boolean): ByteArray {
        val buf = ByteArray(32*1024)
        val bytes = ByteArrayOutputStream()
        var length = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            length += n
            remaining -= n
            needTransfer(n > 0 && remaining >= 0 && (!wanted || length <= StateContainer.MAX_BYTES),TransferIssue.LIMIT)
            if (wanted) bytes.write(buf,0,n)
        }
        return bytes.toByteArray()
    }

    fun single(name: String, input: InputStream, id: String? = null) {
        needTransfer(++count <= 2048,TransferIssue.LIMIT)
        val content = read(input,true)
        try { keys.add(inbox.stage(name,content,id).key) }
        catch (e: IOException) { failure(name,e) }
    }

    fun archive(input: InputStream) {
        var seen = false
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                needTransfer(!name.startsWith("/") && !name.contains('\\') && name.split('/').none { it == ".." } &&
                    !name.contains(':') && name.length <= 1024, TransferIssue.ZIP)
                if (!entry.isDirectory && SaveRecognition.supports(name)) {
                    seen = true
                    single(name,zip)
                } else {
                    needTransfer(++count <= 2048,TransferIssue.LIMIT)
                    read(zip,false)
                }
            }
        }
        needTransfer(seen, TransferIssue.ZIP)
    }
}
