// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** E5-E: the private recordings index. */
class RecordingIndexTest {
    private fun e(path: String, name: String = "a.mp4") = RecordingEntry(path, "g1", "GBA", name, 1000, 2048, 5000, 480, 320, true, "saf")

    @Test fun roundTrip_withAwkwardText() {
        val list = listOf(e("Recordings/GBA/x_1/a.mp4"), e("content://media/1", "tab\there\nnew\\line.mp4").copy(source = "mediastore", missing = true, hasAudio = false))
        assertEquals(list, RecordingIndex.decode(RecordingIndex.encode(list)))
    }

    @Test fun badLinesSkipped_unknownVersionEmpty() {
        val text = RecordingIndex.encode(listOf(e("p1"))) + "broken\tline\n" + RecordingIndex.encode(listOf(e("p2"))).substringAfter('\n')
        assertEquals(listOf("p1", "p2"), RecordingIndex.decode(text).map { it.path })
        assertTrue(RecordingIndex.decode("Other\nx").isEmpty())
        assertTrue(RecordingIndex.decode("").isEmpty())
    }

    /** P6 §7.1: the recording id is a 13th field; lines written before it (12 fields) still read, with no id. */
    @Test fun recId_roundTrip_andOldLinesStillRead() {
        val withId = e("Recordings/GBA/x_1/b.mp4").copy(recId = "0f8c2a7e-1b2c-4d3e-8f90-123456789abc")
        assertEquals(listOf(withId), RecordingIndex.decode(RecordingIndex.encode(listOf(withId))))
        val old = "GaRec1\nRecordings/GBA/x_1/a.mp4\tg1\tGBA\ta.mp4\t1000\t2048\t5000\t480\t320\t1\tsaf\t0\n"
        assertEquals(listOf(e("Recordings/GBA/x_1/a.mp4")), RecordingIndex.decode(old))
        assertEquals("", RecordingIndex.decode(old).single().recId)
    }

    @Test fun rename_keepsExtension_safeName() {
        assertEquals("Boss fight.mp4", RecordingIndex.renamed("x.mp4", "  Boss fight "))
        assertEquals("a_b.mp4", RecordingIndex.renamed("x.mp4", "a/b"))
        assertNull(RecordingIndex.renamed("x.mp4", " .. "))
    }
}
