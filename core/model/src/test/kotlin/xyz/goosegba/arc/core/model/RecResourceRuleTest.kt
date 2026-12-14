// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.model.RecResourceRule.Snap

/** P6 REVIEW-P6-13: the new resource rule accepts bounded ups and downs and catches leaks, with real and made series. */
class RecResourceRuleTest {
    private fun snap(i: Int, ashmem: Int, other: Int = 150, unresolved: Int = 1, codec: Int = 6, pipe: Int = 4, pss: Long = 180_000, rec: Int = 0) =
        Snap("rec$i", ashmem + other + unresolved + pipe, mapOf("ashmem" to ashmem, "file:so" to other, "?" to unresolved, "pipe" to pipe), 70, codec, pss, 12_000, rec)

    private val library = Snap("library", 150, emptyMap(), 66, 0, 180_000, 12_000, 0)
    private fun run(recs: List<Snap>, exit: Snap = recs[6].copy(label = "afterExit"), again: Snap = recs[6].copy(label = "againRec")) =
        RecResourceRule.check(library, recs, exit, again, 4)

    /** The A12 ashmem series of p6g12 (rec 1..20), continued with the same pattern to 40. */
    private val a12 = listOf(12, 18, 18, 18, 18, 18, 18, 18, 20, 18, 18, 18, 18, 24, 24, 24, 18, 24, 24, 24)

    @Test fun realSeries_oscillation_withinRange_accepted() {
        // p6g1 (A16): 21, 23, 27, then 23..27 up and down; continued the same way to 40
        val a16 = listOf(15, 21, 23, 27, 25, 23, 27, 23, 25, 27, 23, 25, 23, 27, 25, 23, 25, 27, 23, 23)
        assertEquals(emptyList<String>(), run((a16 + a16.drop(4) + a16.takeLast(4)).mapIndexed { i, a -> snap(i + 1, a) }))
        // p6greg16b (A16): ashmem flat 21, "?" 1..4
        val q = listOf(1, 1, 3, 1, 1, 1, 1, 1, 1, 2, 1, 1, 1, 1, 1, 4, 1, 1, 4, 1)
        assertEquals(emptyList<String>(), run((q + q).mapIndexed { i, u -> snap(i + 1, 21, unresolved = u) }))
    }

    @Test fun realA12_stepInTheFirstHalf_accepted_stepOnlyLate_refused() {
        // the step to 24 happens inside the first half (recording 14 of 40) and does not go higher: accepted
        val ok = (a12 + a12.drop(10).map { if (it == 12) 18 else it } + a12.takeLast(10)).take(40).mapIndexed { i, a -> snap(i + 1, a) }
        assertEquals(emptyList<String>(), run(ok))
        // the same step only in the second half: a new high there, refused (one step of 6 could be the start of a leak)
        val late = (List(22) { 18 } + List(18) { 24 }).mapIndexed { i, a -> snap(i + 1, a) }
        assertTrue(run(late).any { it.startsWith("descriptor kind ashmem") })
    }

    @Test fun leaks_detected() {
        // one pipe pair left open per recording (what P6RecResourceTest r03 injects)
        val pipes = (1..40).map { snap(it, 21, pipe = 4 + 2 * it) }
        val p = run(pipes)
        assertTrue(p.toString(), p.any { it.startsWith("descriptor kind pipe") } && p.any { it.startsWith("descriptors:") })
        // one descriptor every 10 recordings
        val slow = (1..40).map { snap(it, 21 + it / 10) }
        assertTrue(run(slow).isNotEmpty())
        // codec threads growing by one now and then
        val th = (1..40).map { snap(it, 21, codec = 6 + it / 20) }
        assertTrue(run(th).any { it.startsWith("codec threads") })
        // memory growing 0.5 MB per recording
        val mem = (1..40).map { snap(it, 21, pss = 180_000L + it * 512) }
        assertTrue(run(mem).any { it.startsWith("PSS") })
        // a recording file left open
        val open = (1..40).map { snap(it, 21, rec = if (it == 33) 1 else 0) }
        assertTrue(run(open).any { it.contains("recording file") })
    }

    @Test fun exit_mustRelease() {
        val recs = (1..40).map { snap(it, 21) }
        val stuck = recs.last().copy(label = "afterExit", fdTotal = recs.last().fdTotal + 5)
        assertTrue(run(recs, exit = stuck).any { it.startsWith("after leaving: descriptors") })
        assertTrue(run(recs.take(18)).single().startsWith("too few"))
    }

    @Test fun groups() {
        assertEquals("unresolved", RecResourceRule.group("?"))
        assertEquals("encoder / graphics buffers", RecResourceRule.group("ashmem"))
        assertEquals("inter-process / events", RecResourceRule.group("binder"))
        assertEquals("app files", RecResourceRule.group("file:mp4"))
    }
}
