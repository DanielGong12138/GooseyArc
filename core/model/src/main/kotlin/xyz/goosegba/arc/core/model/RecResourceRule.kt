// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

/**
 * P6 REVIEW-P6-13: the acceptance rule for "many recordings in a row do not leak", used by P6RecResourceTest r02 / r03
 * (the first rule, r01, and its failed runs p6g1 / p6greg16b / p6g12 stay as they are).
 *
 * Why a new rule: in all three r01 runs the system encoder's shared-memory buffers (ashmem) and descriptors that were
 * closed while being listed ("?") went up and down by 2–6 after the 2nd recording, without growing (they came back down
 * after leaving the game). r01 compared every later recording with the 2nd and failed on that. This rule looks for what
 * a leak does — keep making new highs and stay up after the game is left — instead of any single rise:
 *
 *  1. Warm-up: recordings 1..[warmup] (the system encoder opens its pool; measured: A16 ashmem settled at recording 4
 *     in p6g1, 2 in p6greg16b; A12 at 2 in p6g12).
 *  2. Plateau: for the total and for every kind of descriptor, the highest count over the second half of the run
 *     ([split]+1..n) is at most the highest over the first half after warm-up ([warmup]+1..[split]) + [slack].
 *     A leak of one descriptor every 10 recordings or faster makes new highs in the second half and fails.
 *  3. Codec threads: the second half's highest at most the first half's (no growth at all).
 *  4. No descriptor on a recording file (.mp4 / .part) after any saved recording.
 *  5. After leaving the game: total at most the first half's highest; threads at most the library's + 2 + cores
 *     (the shared coroutine pool may keep spare threads).
 *  6. After entering again and recording once: total at most the first half's highest + [slack].
 *  7. Memory: PSS median of the last 10 at most 8 MB above the median of the 10 after warm-up; Java heap 4 MB.
 * Descriptors that cannot be read while being listed are counted as kind "?" after up to 3 re-reads (the read with the
 * fewest "?" is kept, every read is logged); they take part like any other kind.
 */
object RecResourceRule {
    data class Snap(
        val label: String, val fdTotal: Int, val fds: Map<String, Int>, val threads: Int, val codecThreads: Int,
        val pssKb: Long, val heapKb: Long, val recFiles: Int,
    )

    const val warmup = 4
    const val slack = 1

    /** Returns the problems found (empty = accepted). [recs] = one snap after each recording, in order. */
    fun check(library: Snap, recs: List<Snap>, afterExit: Snap, againRec: Snap, cores: Int): List<String> {
        val out = ArrayList<String>()
        val n = recs.size
        if (n < warmup + 2 * 8) return listOf("too few recordings: $n")
        val split = warmup + (n - warmup) / 2
        val first = recs.subList(warmup, split); val second = recs.subList(split, n)
        fun maxOf(xs: List<Snap>, f: (Snap) -> Int) = xs.maxOf(f)
        val firstMaxTotal = maxOf(first) { it.fdTotal }
        val secondMaxTotal = maxOf(second) { it.fdTotal }
        if (secondMaxTotal > firstMaxTotal + slack) out += "descriptors: second half up to $secondMaxTotal, first half up to $firstMaxTotal"
        val kinds = recs.flatMap { it.fds.keys }.toSortedSet()
        for (k in kinds) {
            val a = maxOf(first) { it.fds[k] ?: 0 }; val b = maxOf(second) { it.fds[k] ?: 0 }
            if (b > a + slack) out += "descriptor kind $k: second half up to $b, first half up to $a"
        }
        val ct1 = maxOf(first) { it.codecThreads }; val ct2 = maxOf(second) { it.codecThreads }
        if (ct2 > ct1) out += "codec threads: second half up to $ct2, first half up to $ct1"
        recs.filter { it.recFiles > 0 }.forEach { out += "${it.label}: ${it.recFiles} descriptor(s) on a recording file" }
        if (againRec.recFiles > 0) out += "${againRec.label}: descriptor on a recording file"
        if (afterExit.fdTotal > firstMaxTotal) out += "after leaving: descriptors ${afterExit.fdTotal}, first half up to $firstMaxTotal"
        if (afterExit.threads > library.threads + 2 + cores) out += "after leaving: threads ${afterExit.threads}, library ${library.threads} + 2 + $cores"
        if (againRec.fdTotal > firstMaxTotal + slack) out += "entered again + recorded: descriptors ${againRec.fdTotal}, first half up to $firstMaxTotal"
        fun median(xs: List<Long>) = xs.sorted()[xs.size / 2]
        val pssA = median(recs.subList(warmup, warmup + 10).map { it.pssKb }); val pssB = median(recs.takeLast(10).map { it.pssKb })
        if (pssB > pssA + 8 * 1024) out += "PSS: $pssA -> $pssB kB"
        val hA = median(recs.subList(warmup, warmup + 10).map { it.heapKb }); val hB = median(recs.takeLast(10).map { it.heapKb })
        if (hB > hA + 4 * 1024) out += "Java heap: $hA -> $hB kB"
        return out
    }

    /** Descriptor kind groups for the report: the app's own, the system encoder / graphics, inter-process, unreadable. */
    fun group(kind: String): String = when {
        kind == "?" -> "unresolved"
        kind.startsWith("file:") -> "app files"
        kind in setOf("ashmem", "dmabuf", "ion") || kind.startsWith("/dev/") || kind.contains("dmabuf") || kind.contains("sync_file") -> "encoder / graphics buffers"
        kind in setOf("binder", "socket", "pipe") || kind.startsWith("anon_inode") -> "inter-process / events"
        else -> "other"
    }
}
