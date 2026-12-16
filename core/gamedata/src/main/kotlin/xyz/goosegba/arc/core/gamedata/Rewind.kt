// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

/**
 * Rewind snapshots in memory (F-SPD-05), oldest first, bounded by a byte budget. Snapshots are only
 * the core's own save-state bytes; nothing here is written to disk. Whether rewind works for a real
 * GB / GBC / GBA / NDS game depends on an approved core — this buffer is core-agnostic.
 *
 * D-133 round 2: large snapshots (a melonDS state is ~19.2 MB) are kept deflated ([pushPacked]; the caller deflates
 * off the core thread) and inflated again when the game goes back; the budget counts the stored bytes. Raw 19 MB
 * snapshots left room for 3 of them in the 64 MB app cap (about 6 s of history); deflated, 17 (noise-filled RAM) to
 * several hundred fit. The methods are synchronized: the core thread rewinds while a packer thread adds snapshots.
 */
class RewindBuffer(val budgetBytes: Long) {
    /** [rawLength] > 0: [bytes] is the deflated form of a snapshot of that length. */
    private class Entry(val atMillis: Long, val bytes: ByteArray, val rawLength: Int = 0)

    private val entries = ArrayDeque<Entry>()
    @Volatile var usedBytes = 0L
        private set

    val count @Synchronized get() = entries.size

    /** Seconds of history currently available (newest − oldest). */
    @Synchronized fun availableMillis(): Long = if (entries.size < 2) 0 else entries.last().atMillis - entries.first().atMillis

    /** Adds a snapshot; drops the oldest until the buffer fits the budget again. A snapshot larger than the whole budget is not kept. */
    fun push(atMillis: Long, snapshot: ByteArray) = add(Entry(atMillis, snapshot))

    /**
     * Adds the deflated form [packed] of a snapshot of [rawLength] bytes taken at [atMillis]. A snapshot older than
     * the newest one kept is dropped (it was taken before a rewind that has since discarded newer history).
     */
    fun pushPacked(atMillis: Long, packed: ByteArray, rawLength: Int) { require(rawLength > 0); add(Entry(atMillis, packed, rawLength)) }

    @Synchronized private fun add(e: Entry) {
        if (e.bytes.size > budgetBytes) return
        if (entries.isNotEmpty() && entries.last().atMillis > e.atMillis) return
        entries.addLast(e)
        usedBytes += e.bytes.size
        while (usedBytes > budgetBytes && entries.isNotEmpty()) usedBytes -= entries.removeFirst().bytes.size
    }

    sealed interface Result {
        data class Ok(val snapshot: ByteArray, val wentBackMillis: Long) : Result
        /** "可回溯的时间不足" */
        data object NotEnoughHistory : Result
        /** The snapshot exists but the core refused it. The timeline is still intact. */
        data object Rejected : Result
    }

    /**
     * Goes back [millis] from [now] (the time on the snapshots' clock): returns the newest snapshot that is at least
     * that old and drops everything newer, so the game continues from there and new history builds up. It goes back
     * between [millis] and [millis] + one snapshot interval; [Result.Ok.wentBackMillis] is measured from [now].
     * D-125 RD-FIND-02: measured from the newest snapshot instead, it went back up to one interval further than asked
     * and reported less (2 s interval on the phone: 3 s asked, about 4.5 s gone). Without [now] (callers with no
     * clock) the newest snapshot stands for "now"; a [now] older than the newest snapshot is treated as the newest.
     */
    @Synchronized fun rewind(
        millis: Long,
        now: Long = entries.lastOrNull()?.atMillis ?: 0L,
        restore: (ByteArray) -> Boolean = { true },
    ): Result {
        if (entries.isEmpty()) return Result.NotEnoughHistory
        val newest = maxOf(now, entries.last().atMillis)
        val target = newest - millis
        if (entries.first().atMillis > target) return Result.NotEnoughHistory
        // The packer must not add or evict entries between selection and commit.
        val index = entries.indexOfLast { it.atMillis <= target }
        val e = entries[index]
        val snap = if (e.rawLength == 0) e.bytes else StateContainer.inflate(e.bytes, e.rawLength)
        if (snap == null) { // damaged in memory: never load it, and nothing older is trusted more than "not enough"
            clear(); return Result.NotEnoughHistory
        }
        if (!restore(snap)) return Result.Rejected
        while (entries.lastIndex > index) usedBytes -= entries.removeLast().bytes.size
        return Result.Ok(snap, newest - e.atMillis)
    }

    @Synchronized fun clear() { entries.clear(); usedBytes = 0 }
}

/**
 * Rewind parameters (F-SPD-05): budget ≈ 12 % of the device's available memory; one snapshot per
 * second, every 2 s once taking a snapshot keeps costing more than 6 ms.
 *
 * X-GPQ-07-R1 (D-120): the snapshots are Java heap byte arrays (all Anonymous RSS), so 12 % of the
 * available memory alone could exceed the app's Java heap limit (4 GB free → 480 MB). The budget is
 * therefore also capped at [HEAP_SHARE] of the Java heap limit ([heapMaxBytes], `Runtime.maxMemory()`)
 * and at [capBytes]. Both caps default to "none" so the 12 % rule itself is unchanged.
 */
class RewindPolicy(
    availableMemoryBytes: Long,
    val requestedSeconds: Int = 5,
    heapMaxBytes: Long = Long.MAX_VALUE,
    capBytes: Long = Long.MAX_VALUE,
) {
    val budgetBytes: Long = minOf(
        (availableMemoryBytes * 0.12).toLong(),
        if (heapMaxBytes == Long.MAX_VALUE) Long.MAX_VALUE else (heapMaxBytes * HEAP_SHARE).toLong(),
        capBytes,
    ).coerceAtLeast(0)

    companion object {
        /** Share of the Java heap limit the rewind buffer may use. */
        const val HEAP_SHARE = 0.25
        /** Fixed ceiling used by the app (X-GPQ-07-R1). */
        const val APP_CAP_BYTES = 64L * 1024 * 1024
    }
    var intervalMillis = 1000L
        private set
    private var slowInARow = 0

    /** Report how long the last snapshot took; slows down after 5 slow ones in a row. */
    fun recordCost(nanos: Long) {
        if (nanos > 6_000_000) { if (++slowInARow >= 5) intervalMillis = 2000L } else slowInARow = 0
    }

    /** How many seconds fit, for the "回溯评估" line (F-SPD-06). */
    fun maxSeconds(snapshotBytes: Int): Long = if (snapshotBytes <= 0) 0 else budgetBytes / snapshotBytes * intervalMillis / 1000
}

/** Memory search (F-CHT-03) over one memory region, little-endian values of 8, 16 or 32 bits. */
class MemorySearch(val width: Int) {
    init { require(width == 8 || width == 16 || width == 32) }

    enum class Filter { INCREASED, DECREASED, CHANGED, UNCHANGED, EQUALS }

    private var candidates: IntArray = IntArray(0)
    private var last: ByteArray = ByteArray(0)
    var rounds = 0
        private set
    val remaining get() = candidates.size
    private val step get() = width / 8

    val maxValue: Long get() = if (width == 32) 0xFFFFFFFFL else (1L shl width) - 1

    fun inRange(v: Long) = v in 0..maxValue

    private fun valueAt(mem: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until step) v = v or ((mem[off + i].toLong() and 0xFF) shl (8 * i))
        return v
    }

    /** First round: [value] known → only addresses holding it; null → every address ("初始数值未知"). */
    fun start(mem: ByteArray, value: Long?) {
        require(value == null || inRange(value))
        val all = (0..mem.size - step step step).toList()
        candidates = (if (value == null) all else all.filter { valueAt(mem, it) == value }).toIntArray()
        last = mem.copyOf(); rounds = 1
    }

    fun next(mem: ByteArray, filter: Filter, value: Long? = null) {
        require(filter != Filter.EQUALS || (value != null && inRange(value)))
        candidates = candidates.filter { off ->
            val old = valueAt(last, off); val now = valueAt(mem, off)
            when (filter) {
                Filter.INCREASED -> now > old
                Filter.DECREASED -> now < old
                Filter.CHANGED -> now != old
                Filter.UNCHANGED -> now == old
                Filter.EQUALS -> now == value
            }
        }.toIntArray()
        last = mem.copyOf(); rounds++
    }

    /** First 50 candidates as (offset, current value). */
    fun top(limit: Int = 50): List<Pair<Int, Long>> = candidates.take(limit).map { it to valueAt(last, it) }

    fun reset() { candidates = IntArray(0); last = ByteArray(0); rounds = 0 }

    companion object {
        fun fcRaw(offset: Int, value: Long, width: Int): List<String> = (0 until width / 8).map { i ->
            "%04X:%02X".format(offset + i, (value ushr (8 * i)) and 0xff)
        }

        /** GBA RAW code "AAAAAAAA:VVVV…" for [baseAddress] + offset. */
        fun gbaRaw(baseAddress: Long, offset: Int, value: Long, width: Int): String =
            "%08X:%0${width / 4}X".format(baseAddress + offset, value)

        /** GB GameShark lines "01VVAAAA", one per byte (address little-endian in the code). */
        fun gbGameShark(baseAddress: Int, offset: Int, value: Long, width: Int): List<String> = (0 until width / 8).map { i ->
            val a = baseAddress + offset + i
            val v = (value shr (8 * i)) and 0xFF
            "01%02X%02X%02X".format(v, a and 0xFF, (a shr 8) and 0xFF)
        }
    }
}

/** A stored cheat (F-CHT-01/02). Whether it can be applied depends on the core ([CoreCapability.CHEATS]). */
data class Cheat(val name: String, val format: String, val code: String, val enabled: Boolean)

class CheatStore(private val file: java.io.File, private val faults: FaultInjector = FaultInjector.None) {
    private companion object {
        // A reopened session can hold a different CheatStore for the same path.
        val writes = Any()
    }

    private fun damaged(): Nothing = throw java.io.IOException("Incomplete or ambiguous cheat list")

    fun list(): List<Cheat> {
        if (!file.exists()) return emptyList()
        if (!file.isFile) damaged()
        val bytes = file.readBytes()
        if (bytes.isEmpty()) return emptyList()
        val fields = KeyValue.decode(bytes).toMutableMap()
        // The general KV decoder ignores incomplete lines and collapses duplicate keys.
        val records = bytes.decodeToString(throwOnInvalidSequence = true).lineSequence().count { it.isNotBlank() }
        if (records != fields.size) damaged()
        val n = fields.remove("count")?.toIntOrNull() ?: damaged()
        // Slots are positional. Bound allocation by the actual records, including old lists over 64.
        if (n !in 0..(fields.size / 2)) damaged()
        val entries = List(n) { i ->
            val name = fields.remove("$i.name") ?: damaged()
            val code = fields.remove("$i.code") ?: damaged()
            val format = fields.remove("$i.format") ?: "AUTO"
            val enabled = fields.remove("$i.enabled")?.let { it.toBooleanStrictOrNull() ?: damaged() } ?: false
            Cheat(name, format, code, enabled)
        }
        if (fields.isNotEmpty()) damaged()
        return entries
    }

    fun save(list: List<Cheat>) = synchronized(writes) {
        // Explicit replacements must not discard a damaged original either.
        this.list()
        write(list)
    }

    fun replaceIfUnchanged(before: List<Cheat>, after: List<Cheat>): Boolean = synchronized(writes) {
        if (list() != before) return@synchronized false
        write(after)
        true
    }

    private fun write(list: List<Cheat>) {
        val m = linkedMapOf("count" to list.size.toString())
        list.forEachIndexed { i, c -> m["$i.name"] = c.name; m["$i.format"] = c.format; m["$i.code"] = c.code; m["$i.enabled"] = c.enabled.toString() }
        AtomicFiles.write(file, KeyValue.encode(m), faults)
    }

    fun add(c: Cheat) = synchronized(writes) { write(list() + c) }
}
