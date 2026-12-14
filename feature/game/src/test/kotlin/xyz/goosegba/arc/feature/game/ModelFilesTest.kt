// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CancellationException

class ModelFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun files() = ModelFiles(tmp.root, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", 3)

    @Test fun onlyVerifiedVersionSurvives() {
        val m = files()
        assertFalse(m.valid {})
        m.install("abc".byteInputStream()) {}
        assertTrue(files().valid {})
        tmp.newFile("0".repeat(64) + ".gam")
        val keep = tmp.newFile("unrelated")
        m.clean(false)
        assertEquals(setOf(m.current, keep), tmp.root.listFiles()!!.toSet())
        m.current.writeText("bad")
        assertFalse(files().valid {})
        m.clean(true)
        assertEquals(setOf(keep), tmp.root.listFiles()!!.toSet())
    }

    @Test fun shortOversizeWrongDigestAndCancellationKeepPreviousCopy() {
        val m = files()
        m.install("abc".byteInputStream()) {}
        listOf("", "a", "abd", "abcdef").forEach { bad ->
            assertTrue(runCatching { m.install(bad.byteInputStream()) {} }.exceptionOrNull() is ModelFiles.InvalidPack)
        }
        assertTrue(runCatching {
            m.install("abc".byteInputStream()) { if (it > 0) throw CancellationException() }
        }.exceptionOrNull() is CancellationException)
        assertEquals(listOf(m.current), tmp.root.listFiles()!!.toList())
        assertTrue(m.valid {})
    }
}
