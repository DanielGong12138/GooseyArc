// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P6 §7.3 the media backup `.gamedia`: writing, reading, every refusal; the full backup still refuses recordings. */
class MediaBackupTest {
    private val scratch: File = Files.createTempDirectory("media").toFile()
    @After fun tearDown() { scratch.deleteRecursively() }

    private val app = AppInfo("xyz.goosegba.arc", "1.0", 1, "GooseyArc")
    private fun png(n: Int) = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10) + ByteArray(300) { (n + it).toByte() }
    private fun mp4(n: Int, size: Int = 700_000) = byteArrayOf(0, 0, 0, 0x20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()) + ByteArray(size) { (it * 31 + n).toByte() }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val shot = "Screenshots/GBA/Test_abc/shot1.png"
    private val rec = "Recordings/GBA/Test_abc/Test_20261209.mp4"
    private val recMeta = mapOf("recId" to "0f8c2a7e-1b2c-4d3e-8f90-123456789abc", "gameId" to "demo-5", "platform" to "GBA", "durationMs" to "2500", "bogus" to "x")

    private fun write(kinds: Set<MediaKind> = MediaKind.entries.toSet()): Pair<ByteArray, MediaManifest> {
        val out = ByteArrayOutputStream()
        val m = MediaWriter(out, app, 1_796_000_000_000L).use { w ->
            if (MediaKind.SCREENSHOTS in kinds) w.add(shot, png(1).size.toLong(), mapOf("gameId" to "demo-5")) { ByteArrayInputStream(png(1)) }
            if (MediaKind.RECORDINGS in kinds) w.add(rec, mp4(2).size.toLong(), recMeta) { ByteArrayInputStream(mp4(2)) }
            w.finish(kinds)
        }
        return out.toByteArray() to m
    }
    private fun verify(b: ByteArray) = MediaReader.verify(ByteArrayInputStream(b), File(scratch, "v"))
    private fun bad(b: ByteArray): BackupProblem = (verify(b) as MediaRead.Bad).problem

    private fun zipOf(entries: List<Pair<String, ByteArray>>, manifest: String?): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
            if (manifest != null) { z.putNextEntry(ZipEntry("manifest.json")); z.write(manifest.toByteArray()); z.closeEntry() }
        }
        return out.toByteArray()
    }
    private fun manifestFor(vararg files: Pair<String, ByteArray>, version: Int = 1, format: String = MediaFormat.FORMAT): String =
        MediaManifest(version, 1L, app, setOf(MediaKind.RECORDINGS, MediaKind.SCREENSHOTS), files.map { (p, b) -> MediaFile(p, MediaFormat.classify(p) ?: MediaKind.RECORDINGS, b.size.toLong(), sha(b)) })
            .toJson().replace("\"formatVersion\": 1", "\"formatVersion\": $version").replace(MediaFormat.FORMAT, format)

    @Test fun roundTrip_bothKinds_metaKeptOnlyKnownKeys() {
        val (b, m) = write()
        val r = verify(b) as MediaRead.Ok
        assertEquals(m, r.manifest)
        assertEquals(1, r.manifest.count(MediaKind.SCREENSHOTS)); assertEquals(1, r.manifest.count(MediaKind.RECORDINGS))
        val f = r.manifest.files.single { it.kind == MediaKind.RECORDINGS }
        assertEquals(sha(mp4(2)), f.sha256)
        assertEquals("2500", f.meta["durationMs"]); assertNull(f.meta["bogus"])
        // the second pass hands each file over with its manifest entry
        val got = HashMap<String, String>()
        MediaReader.entries(ByteArrayInputStream(b), r.manifest) { mf, s -> got[mf.path] = sha(s.readBytes()) }
        assertEquals(mapOf(shot to sha(png(1)), rec to sha(mp4(2))), got)
    }

    @Test fun oneKindOnly() {
        val (b, _) = write(setOf(MediaKind.RECORDINGS))
        val m = (verify(b) as MediaRead.Ok).manifest
        assertEquals(setOf(MediaKind.RECORDINGS), m.kinds); assertEquals(listOf(rec), m.files.map { it.path })
    }

    @Test fun classify_onlyMediaPaths() {
        assertEquals(MediaKind.RECORDINGS, MediaFormat.classify(rec))
        assertEquals(MediaKind.SCREENSHOTS, MediaFormat.classify(shot))
        for (p in listOf("Saves/GBA/x_1/game.sav", "Recordings/GBA/x.mp4", "Recordings/gba/x_1/a.mp4", "Recordings/GBA/x_1/a.mkv", "Recordings/GBA/x_1/sub/a.mp4",
                "Recordings/GBA/../a.mp4", "Screenshots/GBA/x_1/a.jpg", "Backups/a.gabackup", "/Recordings/GBA/x_1/a.mp4")) assertNull(p, MediaFormat.classify(p))
    }

    @Test fun refusals() {
        val r = mp4(3, 1000)
        // unfinished: no manifest
        assertEquals(BackupProblem.CORRUPT, bad(zipOf(listOf("data/$rec" to r), null)))
        assertEquals(BackupProblem.NOT_A_BACKUP, bad(zipOf(emptyList(), null)))
        // manifest of another format (a full backup) / a newer version
        assertEquals(BackupProblem.NOT_A_BACKUP, bad(zipOf(listOf("data/$rec" to r), manifestFor(rec to r, format = BackupFormat.FORMAT))))
        assertEquals(BackupProblem.UNSUPPORTED_VERSION, bad(zipOf(listOf("data/$rec" to r), manifestFor(rec to r, version = 2))))
        // a changed byte / a file not listed / a listed file missing
        val changed = r.copyOf().also { it[500] = (it[500] + 1).toByte() }
        assertEquals(BackupProblem.MISMATCH, bad(zipOf(listOf("data/$rec" to changed), manifestFor(rec to r))))
        assertEquals(BackupProblem.MISMATCH, bad(zipOf(listOf("data/$rec" to r, "data/$shot" to png(4)), manifestFor(rec to r))))
        assertEquals(BackupProblem.MISMATCH, bad(zipOf(emptyList(), manifestFor(rec to r))))
        // paths: traversal, other data, other top-level names
        assertEquals(BackupProblem.UNSAFE_PATH, bad(zipOf(listOf("data/Recordings/GBA/../../x.mp4" to r), manifestFor())))
        assertEquals(BackupProblem.NOT_ALLOWED_FILE, bad(zipOf(listOf("data/Saves/GBA/x_1/game.sav" to ByteArray(8192)), manifestFor())))
        assertEquals(BackupProblem.NOT_ALLOWED_FILE, bad(zipOf(listOf("evil.sh" to "#!".toByteArray()), manifestFor())))
        // executable content under a media name
        val elf = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()) + ByteArray(100)
        assertEquals(BackupProblem.NOT_ALLOWED_FILE, bad(zipOf(listOf("data/$rec" to elf), manifestFor(rec to elf))))
        // cut short
        val (b, _) = write()
        assertTrue(verify(b.copyOf(b.size / 2)) is MediaRead.Bad)
        // cut only in the ZIP's own directory at the end: every entry and the manifest are whole (p6mb1 m05)
        for (k in listOf(1, 10, 21, 60)) assertEquals("cut $k", BackupProblem.CORRUPT, bad(b.copyOf(b.size - k)))
        // a stray byte after the end record
        assertEquals(BackupProblem.CORRUPT, bad(b + byteArrayOf(0)))
    }

    @Test fun interruptedWriter_isNeverAValidBackup() {
        val out = ByteArrayOutputStream()
        val w = MediaWriter(out, app, 1L) { p -> if (p.startsWith(rec) && p.contains('@')) throw java.io.IOException("disk full") }
        w.add(shot, -1, emptyMap()) { ByteArrayInputStream(png(1)) }
        runCatching { w.add(rec, -1, emptyMap()) { ByteArrayInputStream(mp4(5)) } }
        w.close()
        assertTrue(verify(out.toByteArray()) is MediaRead.Bad)
    }

    @Test fun sourceChangingDuringTheCopy_fails() {
        val out = ByteArrayOutputStream()
        MediaWriter(out, app, 1L).use { w ->
            val e = runCatching { w.add(rec, 10, emptyMap()) { ByteArrayInputStream(mp4(6)) } }.exceptionOrNull()
            assertTrue(e is java.io.IOException)
        }
    }

    /** The full backup format is unchanged: it still refuses recordings, and refuses a media backup as a whole. */
    @Test fun fullBackup_stillRefusesRecordingsAndMediaBackups() {
        assertNull(BackupFormat.classify(rec))
        val (b, _) = write()
        val r = BackupReader.verify(ByteArrayInputStream(b), File(scratch, "full"))
        assertTrue(r is ReadResult.Bad && r.problem == BackupProblem.NOT_ALLOWED_FILE)
        val shotsOnly = write(setOf(MediaKind.SCREENSHOTS)).first
        val r2 = BackupReader.verify(ByteArrayInputStream(shotsOnly), File(scratch, "full2"))
        assertTrue("$r2", r2 is ReadResult.Bad && r2.problem == BackupProblem.NOT_A_BACKUP)
    }

    /** The example in docs/expansion/example-media-backup/ is a valid version-1 file for the real reader. */
    @Test fun documentedExample_isAccepted() {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "docs/expansion/example-media-backup").isDirectory) dir = dir.parentFile
        val f = File(dir!!, "docs/expansion/example-media-backup").listFiles()!!.single { it.name.endsWith(".gamedia") }
        val r = f.inputStream().use { MediaReader.verify(it, File(scratch, "example")) }
        assertTrue("$r", r is MediaRead.Ok)
        r as MediaRead.Ok
        assertEquals(2, r.manifest.files.size)
        assertEquals(setOf(MediaKind.SCREENSHOTS, MediaKind.RECORDINGS), r.manifest.files.map { it.kind }.toSet())
        assertEquals("0f8c2a7e-1b2c-4d3e-8f90-123456789abc", r.manifest.files.first { it.kind == MediaKind.RECORDINGS }.meta["recId"])
    }
}
