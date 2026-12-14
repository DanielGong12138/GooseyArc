// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.BackupSource
import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.DataEvents
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.newStateHeader
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.FileTree
import xyz.goosegba.arc.core.storage.GameRef
import xyz.goosegba.arc.core.storage.StorageCore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** E2-A on the JVM (owner test list 1–6): the container and its reader. */
class BackupTest : BackupFixture() {
    // ---- 1. generation and verification ----

    @Test fun t01_fullBackup_manifestMatchesEveryFile_andNothingForbidden() {
        seed()
        val (f, r) = backup()
        assertTrue(r.skipped.isEmpty())
        val s = staged(f)
        val paths = s.manifest.files.map { it.path }.toSet()
        assertTrue(paths.toString(), paths.contains("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/core-mock/game.sav"))
        assertTrue(paths.contains("SaveStates/GBA/Pocket Quest_aaaaaaaaaaaa/core-mock/slot-1.gadevstate"))
        assertTrue(paths.any { it.startsWith("SaveBackups/GBA/Pocket Quest_aaaaaaaaaaaa/core-mock/b-") && it.endsWith(".sav") })
        assertTrue(paths.contains("Cheats/GBA/Pocket Quest_aaaaaaaaaaaa/cheats.txt"))
        assertTrue(paths.contains("Saves/GBA/Star Racer_bbbbbbbbbbbb/core-mock/game.sav"))
        assertTrue(paths.contains("Collections/library.json"))
        assertTrue(paths.contains("Covers/$idA.png"))
        assertTrue(paths.none { it.startsWith("ROMs/") || it.endsWith(".prev") || it.contains(".reserve") || it.contains(".tmp-") })
        assertEquals(2, s.manifest.games.size)
        assertEquals("mock", s.manifest.games.first().coreId); assertEquals("1", s.manifest.games.first().coreVersion)
        val st = s.manifest.files.first { it.path.endsWith("slot-1.gadevstate") }
        assertEquals("mock", st.extra["coreId"]); assertEquals("1", st.extra["coreVersion"])
        // every staged file equals its source byte for byte
        assertArrayEquals(sav(1), s.bytes("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/core-mock/game.sav"))
        assertEquals(BackupFormat.VERSION, s.manifest.formatVersion)
        assertEquals(1_796_000_000_000L, s.manifest.createdAt)
    }

    @Test fun t01b_verifyWithoutStaging_andManifestPeek() {
        seed()
        val (f, r) = backup()
        val v = f.inputStream().use { BackupReader.verify(it, File(base, "verify")) }
        assertTrue(v.toString(), v is ReadResult.Ok)
        assertTrue((v as ReadResult.Ok).staged.paths.isEmpty()) // nothing kept on disk
        assertFalse(File(base, "verify/blobs").exists())
        val m = BackupReader.peek(f)
        assertNotNull(m)
        assertEquals(r.manifest.files.size, m!!.files.size)
        assertEquals(r.manifest.toJson(), m.toJson())
        // a backup cut off before its manifest is not listed as a backup
        val cut = File(base, "cut.gabackup").apply { writeBytes(f.readBytes().copyOf((f.length() * 2 / 3).toInt())) }
        assertEquals(null, BackupReader.peek(cut))
        assertTrue(cut.inputStream().use { BackupReader.verify(it, File(base, "verify")) } is ReadResult.Bad)
        // one flipped byte in a save is found by the full check
        val bytes = f.readBytes()
        val bad = File(base, "flip.gabackup").apply { writeBytes(bytes.copyOf().also { b -> b[200] = (b[200].toInt() xor 0x55).toByte() }) }
        assertTrue(bad.inputStream().use { BackupReader.verify(it, File(base, "verify")) } is ReadResult.Bad)
    }

    // ---- 2. selective backup ----

    @Test fun t02_selectiveBackup_onlyChosenCategories() {
        seed()
        val (f, _) = backup(setOf(Category.GAME_SAV))
        val cats = staged(f).manifest.files.map { it.category }.toSet()
        assertEquals(setOf(Category.GAME_SAV, Category.GAME_INFO), cats)
        val (g, _) = backup(setOf(Category.NOTES, Category.COVERS))
        assertEquals(setOf(Category.NOTES, Category.COVERS), staged(g).manifest.files.map { it.category }.toSet())
        assertEquals(idA, staged(g).manifest.files.single { it.category == Category.NOTES }.contentId)
    }

    // ---- 3. concurrent save writes ----

    @Test fun t03_saveWrittenDuringBackup_isOneCompleteVersion() {
        seed()
        val versions = (1..40).map { sav(it) }
        val shas = versions.map { xyz.goosegba.arc.core.gamedata.sha256(it) }.toSet()
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val t = Thread { var i = 0; while (!stop.get()) { runCatching { store(idA).sav.write(versions[i++ % versions.size]) } } }
        t.start()
        try {
            repeat(5) {
                val (f, _) = backup(setOf(Category.GAME_SAV))
                val s = staged(f)
                val e = s.manifest.files.single { it.path == "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/core-mock/game.sav" }
                assertTrue("backed-up SAV is one of the complete versions", e.sha256 in shas)
            }
        } finally { stop.set(true); t.join() }
    }

    // ---- 4. interruption and no space ----

    @Test fun t04_interruptedOrNoSpace_neverAValidBackup_andDataUntouched() {
        seed()
        val before = snapshot()
        val f = File(base, "cut.gabackup")
        val r = runCatching { f.outputStream().use { o -> backup(out = o, faults = { p -> if (p.contains("slot-2")) throw IOException("killed") }) } }
        assertTrue(r.isFailure)
        assertEquals(BackupProblem.CORRUPT, (stage(f) as ReadResult.Bad).problem)
        val full = object : OutputStream() {
            var n = 0
            override fun write(b: Int) { if (++n > 4000) throw IOException("ENOSPC (No space left on device)") }
            override fun write(b: ByteArray, off: Int, len: Int) { n += len; if (n > 4000) throw IOException("ENOSPC (No space left on device)") }
        }
        val r2 = runCatching { backup(out = full) }
        assertTrue(r2.isFailure && xyz.goosegba.arc.core.gamedata.isNoSpace(r2.exceptionOrNull()!!))
        assertEquals("source data unchanged", before, snapshot())
    }

    // ---- 5. damaged backups ----

    @Test fun t05_damagedBackups_areRefused() {
        seed()
        val (f, _) = backup()
        val bytes = f.readBytes()
        // truncated
        val cut = File(base, "cut.gabackup").apply { writeBytes(bytes.copyOf(bytes.size / 2)) }
        assertTrue(stage(cut) is ReadResult.Bad)
        // one byte changed inside compressed data
        val flipped = bytes.copyOf().also { it[200] = (it[200] + 1).toByte() }
        val ff = File(base, "flip.gabackup").apply { writeBytes(flipped) }
        val r = stage(ff)
        assertTrue(r.toString(), r is ReadResult.Bad && (r.problem == BackupProblem.CORRUPT || r.problem == BackupProblem.MISMATCH || r.problem == BackupProblem.UNSAFE_PATH || r.problem == BackupProblem.NOT_ALLOWED_FILE))
        // not a zip at all
        assertTrue(stage(File(base, "x.gabackup").apply { writeBytes(ByteArray(100) { 7 }) }) is ReadResult.Bad)
        // manifest checksum does not match a file
        val bad = zipOf(listOf("data/Saves/GBA/X_aaaaaaaaaaaa/game.sav" to sav(1)), manifestFor(listOf("Saves/GBA/X_aaaaaaaaaaaa/game.sav" to sav(2))))
        assertEquals(BackupProblem.MISMATCH, (stage(bad) as ReadResult.Bad).problem)
        // file not in manifest / listed but missing
        assertEquals(BackupProblem.MISMATCH, (stage(zipOf(listOf("data/Saves/GBA/X_aaaaaaaaaaaa/game.sav" to sav(1)), manifestFor(emptyList()))) as ReadResult.Bad).problem)
        assertEquals(BackupProblem.MISMATCH, (stage(zipOf(emptyList(), manifestFor(listOf("Saves/GBA/X_aaaaaaaaaaaa/game.sav" to sav(1))))) as ReadResult.Bad).problem)
        // newer format / foreign format
        assertEquals(BackupProblem.UNSUPPORTED_VERSION, (stage(zipOf(emptyList(), manifestFor(emptyList(), version = 2))) as ReadResult.Bad).problem)
        assertEquals(BackupProblem.NOT_A_BACKUP, (stage(zipOf(emptyList(), "{\"format\":\"other\",\"formatVersion\":1}")) as ReadResult.Bad).problem)
        assertTrue("staging cleaned after a refusal", !File(base, "staging").exists())
    }

    // ---- 6. hostile archives ----

    @Test fun t06_hostileArchives_areRefusedBeforeAnythingIsWritten() {
        val ok = sav(1)
        fun refuse(name: String, bytes: ByteArray = ok, expected: BackupProblem) {
            val z = zipOf(listOf(name to bytes), manifestFor(listOf(name.removePrefix("data/") to bytes)))
            val r = stage(z)
            assertTrue("$name: $r", r is ReadResult.Bad && r.problem == expected)
        }
        refuse("data/../evil.sav", expected = BackupProblem.UNSAFE_PATH)
        refuse("data/Saves/GBA/X/../../../../evil", expected = BackupProblem.UNSAFE_PATH)
        refuse("/data/abs.sav", expected = BackupProblem.UNSAFE_PATH)
        refuse("data/C:/Windows/x.sav", expected = BackupProblem.UNSAFE_PATH)
        refuse("data\\Saves\\x.sav", expected = BackupProblem.UNSAFE_PATH)
        refuse("data/Saves/GBA/X_a/ga\u0000me.sav", expected = BackupProblem.UNSAFE_PATH)
        refuse("data/ROMs/GBA/game.gba", expected = BackupProblem.NOT_ALLOWED_FILE)
        refuse("data/lib/arm64-v8a/libcore.so", expected = BackupProblem.NOT_ALLOWED_FILE)
        refuse("data/Layouts/run.sh", expected = BackupProblem.NOT_ALLOWED_FILE)
        refuse("evil.txt", expected = BackupProblem.NOT_ALLOWED_FILE)
        // executable content under an allowed name
        refuse("data/Layouts/gba-land.json", byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()) + ByteArray(64), BackupProblem.NOT_ALLOWED_FILE)
        refuse("data/Covers/x.png", byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4) + ByteArray(64), BackupProblem.NOT_ALLOWED_FILE)
        // duplicate entries
        // (ZipOutputStream refuses equal names, so the second name is written with one letter changed and patched)
        val dup = zipOf(listOf("data/Saves/GBA/X_aaaaaaaaaaaa/game.sav" to ok, "data/Saves/GBA/X_aaaaaaaaaaaa/game.sbv" to sav(2)), manifestFor(listOf("Saves/GBA/X_aaaaaaaaaaaa/game.sav" to ok)))
        dup.writeBytes(String(dup.readBytes(), Charsets.ISO_8859_1).replace("game.sbv", "game.sav").toByteArray(Charsets.ISO_8859_1))
        assertEquals(BackupProblem.DUPLICATE_ENTRY, (stage(dup) as ReadResult.Bad).problem)
        // compression bomb: 30 MB that deflate ~1000:1 (floor lowered from 1 GB so the test stays small)
        val bomb = File(base, "bomb.gabackup")
        ZipOutputStream(bomb.outputStream()).use { z -> z.putNextEntry(ZipEntry("data/Covers/bomb.png")); z.write(png(1)); val zero = ByteArray(1 shl 20); repeat(30) { z.write(zero) }; z.closeEntry() }
        assertEquals(BackupProblem.SUSPICIOUS_COMPRESSION, (stage(bomb, ReadLimits(maxRatio = 100, ratioFloorBytes = 8L * 1024 * 1024)) as ReadResult.Bad).problem)
        // …while a 2 MB empty save (0xFF, the same ratio; the largest a save may be) is a normal file under the default limits
        val emptySave = ByteArray(2 * 1024 * 1024) { 0xFF.toByte() }
        val big = zipOf(listOf("data/Saves/NDS/Y_cccccccccccc/game.sav" to emptySave), manifestFor(listOf("Saves/NDS/Y_cccccccccccc/game.sav" to emptySave)))
        assertTrue(stage(big).toString(), stage(big) is ReadResult.Ok)
        // over the size of its category, too many entries, too much in total
        refuse("data/Saves/GBA/X_aaaaaaaaaaaa/game.sav", ByteArray(3 * 1024 * 1024), BackupProblem.TOO_LARGE)
        val many = zipOf((1..30).map { "data/Covers/c$it.png" to png(it) }, manifestFor((1..30).map { "Covers/c$it.png" to png(it) }))
        assertEquals(BackupProblem.TOO_MANY_FILES, (stage(many, ReadLimits(maxEntries = 10)) as ReadResult.Bad).problem)
        assertEquals(BackupProblem.TOO_LARGE, (stage(many, ReadLimits(maxTotalBytes = 1000)) as ReadResult.Bad).problem)
        // no space while staging
        assertEquals(BackupProblem.NO_SPACE, (many.inputStream().use { BackupReader.stage(it, File(base, "staging"), freeBytes = { 10L }) } as ReadResult.Bad).problem)
        // nothing reached the data folders
        assertFalse(gamedata.exists())
    }

    // ---- helpers for hand-made archives ----

    private fun manifestFor(files: List<Pair<String, ByteArray>>, version: Int = 1): String =
        Manifest(version, 1L, app, setOf(Category.GAME_SAV), emptyList(), files.map { (p, b) -> ManifestFile(p, BackupFormat.classify(p) ?: Category.GAME_SAV, b.size.toLong(), xyz.goosegba.arc.core.gamedata.sha256(b), null) }).toJson()

    private fun zipOf(entries: List<Pair<String, ByteArray>>, manifest: String?): File {
        val f = File(base, "hand-${System.nanoTime()}.gabackup")
        ZipOutputStream(f.outputStream()).use { z ->
            for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
            if (manifest != null) { z.putNextEntry(ZipEntry("manifest.json")); z.write(manifest.toByteArray()); z.closeEntry() }
        }
        return f
    }

    @Suppress("unused") private fun bytesOf(f: File) = ByteArrayOutputStream().also { it.write(f.readBytes()) }.toByteArray()

    @Test fun t07_localOnlyDemoCard_notInFullBackup_notAdopted_othersComplete() {
        // D-110: a development demo card's data (marked from its library flag) is never collected, even when its save
        // state header would let the collector adopt it as a game no longer in the library
        seed()
        val idD = "d".repeat(12) + "4".repeat(52)
        core.localOnly.mark(idD, "demo")
        store(idD).sav.write(sav(5))
        store(idD).slots.save(1, xyz.goosegba.arc.core.gamedata.newStateHeader(idD, "Demo Card", xyz.goosegba.arc.core.model.Platform.GBA, mock), ByteArray(3000) { 5 }, byteArrayOf(5))
        val (f, r) = backup()
        assertTrue(r.skipped.isEmpty())
        val s = staged(f)
        assertTrue(s.manifest.files.none { it.path.contains("dddddddddddd") })
        assertEquals("only the two ordinary games", 2, s.manifest.games.size)
        assertTrue(s.manifest.files.any { it.path == "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/core-mock/game.sav" })
        assertEquals(null, core.knownGame(idD))
    }
}
