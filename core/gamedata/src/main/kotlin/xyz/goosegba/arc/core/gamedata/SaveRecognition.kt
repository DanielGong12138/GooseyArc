// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform
import java.io.IOException
import java.text.Normalizer
import java.util.Locale

enum class TransferKind { BATTERY, DSV, RTC, STATE }
enum class TransferIssue {
    FORMAT, SIZE, EMPTY, CORRUPT, CORE, SLOT, RTC, ROM, CHANGED, OWNER, NO_SPACE, IO, LIMIT, ZIP, SAME, LOCKED, BUSY,
}
class TransferFailure(val issue: TransferIssue) : IOException(issue.name)
internal fun needTransfer(ok: Boolean, reason: TransferIssue) { if (!ok) throw TransferFailure(reason) }

data class IncomingSave(
    val key: String, val name: String, val digest: String, val bytes: Int, val kind: TransferKind,
    val rom: String? = null, val platform: Platform? = null, val archived: Boolean = false,
)
data class MigrationGame(val game: Game, val capacity: Int?, val coreId: String?, val stamp: CoreStamp?)

/** Names suggest a target, never authorize a write. Only a full ROM id from verified metadata binds it. */
object SaveRecognition {
    private val formats = setOf("sav", "srm", "bak", "dsv", "rtc", "ram", "sram", "gadevstate", "state", "ss", "sgm", "dst")
    private val prefix = Regex("""(?:^|[_ .-])([0-9a-fA-F]{12}|[0-9a-fA-F]{64})(?:$|\.)""")
    private val version = Regex("""(?i)(?:ver(?:sion)?\.?|v|rev(?:ision)?|版(?:本)?)\s*\d+(?:[._-]\d+)*[a-z]?|\b\d+(?:\.\d+)+\b""")
    private val translation = Regex("""(?i)[\[【(（][^\]】)）]{0,40}(?:汉化|漢化|中文|简中|繁中|翻译|translation)[^\]】)）]{0,30}[\]】)）]|(?:汉化|漢化|简体中文|繁體中文|简中|繁中|中文)(?:版|补丁)?""")
    private val suffix = Regex("""(?i)(?:\.(?:sav|srm|bak|dsv|rtc|ram|sram|gadevstate|gbc?|gba|nes|nds))+$""")
    private val clean = Regex("""[^\p{L}\p{N}]""")

    fun supports(name: String): Boolean = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in formats
    private fun normalized(text: String, loose: Boolean): String {
        val value = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace(suffix, "")
        return (if (loose) value.replace(translation,"").replace(version,"") else value).replace(clean,"")
    }

    private fun apparentPlatform(name: String): Platform? {
        val path = name.lowercase(Locale.ROOT).split('/', '.')
        return when {
            "nds" in path || "dsv" in path -> Platform.NDS
            "gba" in path -> Platform.GBA
            "gbc" in path -> Platform.GBC
            "gb" in path -> Platform.GB
            "fc" in path || "nes" in path -> Platform.FC
            else -> null
        }
    }

    /** A valid outer digest is necessary, but the payload also needs the active native layout. */
    fun compatibleSnapshot(file: StateFile, id: String, platform: Platform, core: CoreStamp?): Boolean {
        val h = file.header
        if (core == null || core.isTestCore || h.formatVersion !in 1..StateContainer.READ_VERSION ||
            h.kind !in listOf(SaveKind.SAVE_STATE,SaveKind.RESUME) ||
            StateContainer.compat(h,id,core,platform)!=StateCompat.Ok) return false
        val b = file.state
        if (b.size<16) return false
        val data = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        return when (platform.filterGroup) {
            Platform.GB,Platform.GBC -> core.id=="mgba" && b.size==0x11800 && data.getInt(0)==0x00400003
            Platform.GBA -> core.id=="mgba" && b.size==0x61000 && data.getInt(0)==0x01000007
            Platform.FC -> core.id=="fc" && b.size>32 && data.getInt(0)==0x31434647 && data.getInt(4)==1 &&
                data.getInt(8)==b.size && data.getInt(16)==java.util.zip.CRC32().apply { update(b,20,b.size-20) }.value.toInt()
            Platform.NDS -> {
                val end = data.getInt(8)
                if (core.id!="melonds" || data.getInt(0)!=0x4e4c454d || data.getInt(4)!=13 || end !in 32..b.size) return false
                var offset = 16
                var slot = false
                var cart = false
                while (offset < end) {
                    if (end-offset<16) return false
                    val size = data.getInt(offset+4)
                    if (size !in 16..(end-offset)) return false
                    when (data.getInt(offset)) {
                        0x4353444e -> { if (slot || size<24) return false; slot=true } // NDSC
                        0x5343444e -> { if (cart || size<28) return false; cart=true } // NDCS
                    }
                    offset+=size
                }
                slot && cart
            }
            else -> false
        }
    }

    fun identify(name: String, bytes: ByteArray, contentId: String? = null): IncomingSave {
        needTransfer(bytes.isNotEmpty(), TransferIssue.EMPTY)
        needTransfer(name.length in 1..1024 && name.none { it.isISOControl() }, TransferIssue.FORMAT)
        needTransfer(contentId == null || contentId.matches(Regex("[a-f0-9]{64}")), TransferIssue.ROM)
        val ext = name.lowercase(Locale.ROOT).substringAfterLast('.')
        var rom = contentId
        var platform = apparentPlatform(name)
        val kind = when {
            bytes.size >= 8 && String(bytes, 0, 8, Charsets.US_ASCII) == StateContainer.MAGIC -> {
                val h = (StateContainer.decode(bytes) as? StateDecode.Ok)?.file?.header ?: throw TransferFailure(TransferIssue.CORRUPT)
                needTransfer(h.contentId.matches(Regex("[a-f0-9]{64}")) && (rom == null || rom == h.contentId), TransferIssue.ROM)
                needTransfer(h.kind in listOf(SaveKind.SAVE_STATE, SaveKind.RESUME) && !h.core.isTestCore, TransferIssue.CORE)
                rom = h.contentId
                platform = h.platform
                TransferKind.STATE
            }
            ext == "rtc" -> {
                needTransfer(bytes.size <= 4096, TransferIssue.SIZE)
                TransferKind.RTC
            }
            ext !in setOf("sav","srm","bak","dsv","ram","sram") -> throw TransferFailure(TransferIssue.FORMAT)
            bytes.size > SavRules.MAX_SAV_BYTES -> throw TransferFailure(TransferIssue.SIZE)
            bytes.size >= 16 && String(bytes, bytes.size-16, 16, Charsets.US_ASCII) == "|-DESMUME SAVE-|" -> {
                needTransfer(SavRules.importNdsBytes(bytes,null) is SavImport.Ok, TransferIssue.CORRUPT)
                platform = Platform.NDS
                TransferKind.DSV
            }
            else -> {
                needTransfer(ext != "dsv", TransferIssue.CORRUPT)
                val base = Integer.highestOneBit(bytes.size)
                needTransfer(base >= 512 && (bytes.size-base) in setOf(0,16,48), TransferIssue.SIZE)
                needTransfer(bytes.any { it != bytes[0] } || (bytes[0] != 0.toByte() && bytes[0] != (-1).toByte()), TransferIssue.EMPTY)
                TransferKind.BATTERY
            }
        }
        val hash = sha256(bytes)
        val id = sha256("$name|$hash|$rom".toByteArray())
        return IncomingSave(id,name,hash,bytes.size,kind,rom,platform)
    }

    fun best(file: IncomingSave, games: List<MigrationGame>) = Index(games).best(file)

    /** Normalize a large library once per refresh, rather than once for every imported save. */
    class Index(games: List<MigrationGame>) {
        private val byId = games.filterNot { it.game.isDemo || it.game.platform==Platform.TEST }.associateBy { it.game.id }
        private val exact = mutableMapOf<String,MutableSet<MigrationGame>>()
        private val loose = mutableMapOf<String,MutableSet<MigrationGame>>()
        private val codes = mutableMapOf<String,MutableSet<MigrationGame>>()
        private val ids = mutableMapOf<String,MutableSet<MigrationGame>>()
        init {
            for (target in byId.values) {
                val g = target.game
                val leaf = g.source?.substringAfterLast('/')?.substringAfterLast("%2F")?.takeUnless { it.startsWith(g.id) }
                for (name in listOfNotNull(g.title,leaf)) {
                    normalized(name,false).takeIf { it.isNotEmpty() }?.let { exact.getOrPut(it,::mutableSetOf).add(target) }
                    normalized(name,true).takeIf { it.length>=2 }?.let { loose.getOrPut(it,::mutableSetOf).add(target) }
                }
                ids.getOrPut(g.id.take(12),::mutableSetOf).add(target)
                g.gameCode?.takeIf { it.length>=4 }?.let { codes.getOrPut(it.uppercase(Locale.ROOT),::mutableSetOf).add(target) }
            }
        }

        fun best(file: IncomingSave): MigrationGame? {
            file.rom?.let { return byId[it] }
            val leaf = file.name.substringAfterLast('/')
            val parent = file.name.substringBeforeLast('/',"").substringAfterLast('/')
            val aliases = listOf(leaf,parent).filterNot {
                it.equals("game.sav",true) || it.startsWith("b-") && it.endsWith(".sav") && it.getOrNull(2)?.isDigit()==true
            }
            val hints = aliases.mapNotNull { prefix.find(it)?.groupValues?.get(1)?.lowercase(Locale.ROOT) }
            fun candidates(items: List<MigrationGame>) = items.filter {
                file.platform==null || file.platform.filterGroup==it.game.platform.filterGroup
            }.distinctBy { it.game.id }
            val choices = if (hints.isNotEmpty()) candidates(hints.flatMap { h ->
                if (h.length==64) listOfNotNull(byId[h]) else ids[h].orEmpty().toList()
            }) else {
                candidates(aliases.flatMap { exact[normalized(it,false)].orEmpty() }).ifEmpty {
                    candidates(aliases.flatMap { loose[normalized(it,true)].orEmpty() })
                }.ifEmpty {
                    candidates(leaf.uppercase(Locale.ROOT).split(clean).flatMap { codes[it].orEmpty() })
                }
            }
            if (choices.size<=1) return choices.singleOrNull()
            val size = file.bytes - if (file.kind==TransferKind.DSV) SavRules.DESMUME_FOOTER_BYTES else 0
            return choices.singleOrNull { it.capacity==size }
        }
    }
}
