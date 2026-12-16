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

    @Test fun chinesePackHasIndependentIdentityAndRejectsCorruptImports() {
        val forward = EnglishPack.files(tmp.root)
        val reverse = ChinesePack.files(tmp.root)
        assertNotEquals(forward.current.parentFile, reverse.current.parentFile)
        assertNotEquals(forward.sha, reverse.sha)
        assertNotEquals(forward.size, reverse.size)
        assertTrue(reverse.current.parentFile!!.mkdirs())
        assertTrue(forward.current.parentFile!!.mkdirs())
        forward.current.writeText("forward")
        reverse.current.writeText("prior")
        val source = tmp.newFile("GooseyArc-zh-en.zip").also { it.writeText("bad") }
        assertThrows(ModelFiles.InvalidPack::class.java) {
            source.inputStream().use { reverse.install(it) {} }
        }
        assertThrows(IllegalArgumentException::class.java) { ChinesePack.tokens(source) }
        assertEquals("prior", reverse.current.readText())
        assertEquals("bad", source.readText())
        reverse.clean(true)
        assertEquals("forward", forward.current.readText())
    }

    @Test fun modelNoticesOnlyReadBoundedMetadataInOrder() {
        fun pack(contents: Map<String, String>): java.io.File {
            val file = tmp.newFile()
            java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
                contents.forEach { (name, text) ->
                    val bytes = text.toByteArray()
                    zip.putNextEntry(java.util.zip.ZipEntry(name).apply {
                        method = java.util.zip.ZipEntry.STORED
                        size = bytes.size.toLong()
                        crc = java.util.zip.CRC32().also { it.update(bytes) }.value
                    })
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            return file
        }
        val files = mapOf("LICENSE.txt" to "license", "other" to "skip",
            "NOTICE.txt" to "署名", "MODEL-CARD.md" to "card")
        val original = pack(files - "MODEL-CARD.md")
        val attribution = "CC BY 4.0\n" + EnglishPack.DIGEST
        assertEquals(attribution + "\n\n署名\n\nlicense", EnglishPack.credits(original, attribution))
        assertThrows(java.io.IOException::class.java) { EnglishPack.credits(original, ChinesePack.DIGEST) }
        assertThrows(java.io.IOException::class.java) { EnglishPack.credits(pack(files - "LICENSE.txt"), attribution) }
        assertEquals("署名\n\nlicense\n\ncard", ChinesePack.credits(pack(files)))
        assertThrows(java.io.IOException::class.java) { ChinesePack.credits(pack(files - "NOTICE.txt")) }
        assertThrows(java.io.IOException::class.java) {
            ChinesePack.credits(pack(files + ("LICENSE.txt" to "x".repeat(32769))))
        }
    }

    @Test fun englishImportRejectsTruncationAndKeepsBaseAndOriginal() {
        val base = files()
        base.install("abc".byteInputStream()) {}
        val pack = EnglishPack.files(tmp.root)
        val source = tmp.newFile("GooseyArc-en-zh.zip").apply { writeText("PK") }
        assertTrue(pack.current.parentFile!!.mkdir())
        assertTrue(runCatching { source.inputStream().use { pack.install(it) {} } }
            .exceptionOrNull() is ModelFiles.InvalidPack)
        assertFalse(pack.valid {})
        assertTrue(runCatching { EnglishPack.tokens(source) }.isFailure)
        pack.clean(true)
        assertTrue(base.valid {})
        assertEquals("PK", source.readText())
    }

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
