// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.core.data.CoverStore
import xyz.goosegba.arc.core.data.GameRepository
import xyz.goosegba.arc.core.data.RomImporter
import xyz.goosegba.arc.core.database.GaDatabase
import xyz.goosegba.arc.core.database.GameEntity
import xyz.goosegba.arc.core.model.ImportRejection
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomIdentify
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Real import / library business logic on the device (UI batch 2), with self-made test images
 * (zero-filled data + header fields only; nothing from any real game):
 * multi-file import, GBK-named zip, .gz, duplicates by content, rejection reasons, removal that keeps
 * favourite + cover and never touches the user's file, re-import restoring them, rename and covers.
 */
@RunWith(AndroidJUnit4::class)
class ImportFlowTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: GaDatabase
    private lateinit var repo: GameRepository
    private lateinit var covers: CoverStore
    private val dir by lazy { File(ctx.cacheDir, "import-test-src").apply { deleteRecursively(); mkdirs() } }

    @Before fun setUp() {
        db = GaDatabase.inMemory(ctx)
        covers = CoverStore(ctx)
        repo = GameRepository(db.games(), RomImporter(ctx, db.games()), covers)
    }

    @After fun tearDown() {
        db.close()
        dir.deleteRecursively()
    }

    private fun gba(code: String, salt: Int, size: Int = 128 * 1024) = ByteArray(size).also { b ->
        code.toByteArray().copyInto(b, 0xAC)
        b[0xB2] = 0x96.toByte(); gbaEntry(b)
        var chk = 0
        for (i in 0xA0..0xBC) chk -= b[i].toInt() and 0xFF
        b[0xBD] = ((chk - 0x19) and 0xFF).toByte()
        b[0x200] = salt.toByte()
    }

    private fun gb(cgb: Boolean, salt: Int) = ByteArray(32 * 1024).also { b ->
        if (cgb) b[0x143] = 0x80.toByte()
        var x = 0
        for (i in 0x134..0x14C) x = x - (b[i].toInt() and 0xFF) - 1
        b[0x14D] = (x and 0xFF).toByte()
        b[0x200] = salt.toByte()
    }

    private fun nds(salt: Int) = ByteArray(64 * 1024).also { b ->
        "GAT2".toByteArray().copyInto(b, 0x0C)
        b[0x400] = salt.toByte()
        val c = RomIdentify.crc16(b, 0, 0x15E)
        b[0x15E] = (c and 0xFF).toByte()
        b[0x15F] = (c shr 8).toByte()
    }

    private fun file(name: String, bytes: ByteArray): Uri = Uri.fromFile(File(dir, name).apply { writeBytes(bytes) })

    private fun gbkZip(name: String, inner: String, bytes: ByteArray): Uri {
        val f = File(dir, name)
        ZipOutputStream(FileOutputStream(f), Charset.forName("GBK")).use { z ->
            z.putNextEntry(ZipEntry(inner)); z.write(bytes); z.closeEntry()
        }
        return Uri.fromFile(f)
    }

    @Test fun fcPlainAndArchivedImagesNeedOptInAndValidHeaders() = runBlocking {
        val image = ByteArray(16400).apply { "NES\u001a".toByteArray().copyInto(this); this[4] = 1 }
        val single = file("test.NES", image)
        val zipped = gbkZip("test.zip", "cart.nes", image.clone().apply { this[6] = 2 })
        val gz = Uri.fromFile(File(dir, "sample.nes.gz").apply {
            GZIPOutputStream(FileOutputStream(this)).use { it.write(image.clone().apply { this[6] = 1 }) }
        })
        val bad = file("bad.nes", image.clone().apply { this[6] = 16 })
        val files = listOf(single, zipped, gz, bad)
        assertTrue(repo.importFiles(files).added.isEmpty())
        val result = RomImporter(ctx, db.games(), fcEnabled = true).importFiles(files)
        assertEquals(setOf("test", "cart", "sample"), result.added.map { it.title }.toSet())
        assertTrue(result.added.all { it.platform == Platform.FC })
        assertEquals("bad.nes", result.failed.single().name)
    }

    @Test fun fcCopyKeepsTheBytesThatWereHashedAndRejectsOversizeArchives() = runBlocking {
        val image = ByteArray(16400).apply { "NES\u001a".toByteArray().copyInto(this); this[4] = 1 }
        val source = file("source.nes", image)
        val copy = File(dir, "copied.nes")
        val importer = RomImporter(ctx, db.games(), fcEnabled = true)
        importer.publicCopy = { _, _, _, open ->
            file("source.nes", image.clone().apply { this[16]++ })
            open().use { copy.writeBytes(it.readBytes()) }
            Uri.fromFile(copy).toString()
        }
        val large = ByteArray(Platform.FC_MAX_BYTES.toInt() + 1)
        val zip = gbkZip("oversize.zip", "oversize.NES", large)
        val gz = Uri.fromFile(File(dir, "oversize.nes.gz").apply {
            GZIPOutputStream(outputStream()).use { it.write(large) }
        })
        val result = importer.importFiles(listOf(source, zip, gz))
        val hash = MessageDigest.getInstance("SHA-256").digest(image).joinToString("") { "%02x".format(it) }
        assertEquals(hash, result.added.single().id)
        assertEquals(Platform.FC.name, db.games().game(hash)?.platform)
        assertTrue(copy.readBytes().contentEquals(image))
        assertEquals(List(2) { ImportRejection.ARCHIVE_TOO_LARGE }, result.failed.map { it.reason })
    }

    @Test fun changedGbaTailCannotBePublishedWithAnEarlierSaveKey() = runBlocking {
        val original = gba("GAC1", 3, 128 * 1024 + 13)
        val replacement = original.clone().apply { this[lastIndex]++ }
        val source = file("changing.gba", original)
        val importer = RomImporter(ctx, db.games())
        var published = false
        importer.publicCopy = { _, _, _, open ->
            file("changing.gba", replacement)
            // A failed public write falls back to the private copy of the same changed source.
            try {
                open().use { it.readBytes() }
                published = true
                source.toString()
            } catch (_: java.io.IOException) { null }
        }
        val result = importer.importFiles(listOf(source))
        assertFalse(published)
        assertTrue(result.added.isEmpty())
        assertEquals(ImportRejection.READ_FAILED, result.failed.single().reason)
        assertEquals(0, db.games().count())
        assertTrue(File(dir, "changing.gba").readBytes().contentEquals(replacement))

        importer.publicCopy = null
        val expected = MessageDigest.getInstance("SHA-256").digest(replacement).joinToString("") { "%02x".format(it) }
        assertEquals(expected, importer.importFiles(listOf(source)).added.single().id)
    }

    @Test fun archivedSaveCannotDisplaceAnExtensionlessGbaImage() = runBlocking {
        val image = gba("GAX1", 7, 65549)
        val save = ByteArray(131072).apply { this[0x14D] = (-25).toByte() }
        assertTrue(RomIdentify.isGb(save)) // coincidental header checksum
        val mixed = Uri.fromFile(File(dir, "mixed.zip").apply {
            ZipOutputStream(outputStream()).use { z ->
                z.putNextEntry(ZipEntry("backup/demo.SAV")); z.write(save); z.closeEntry()
                z.putNextEntry(ZipEntry("demo")); z.write(image); z.closeEntry()
            }
        })
        val only = gbkZip("backup.zip", "demo.sav", save)
        val gz = Uri.fromFile(File(dir, "demo.sav.gz").apply {
            GZIPOutputStream(outputStream()).use { it.write(save) }
        })
        val result = repo.importFiles(listOf(mixed, only, gz))
        val hash = MessageDigest.getInstance("SHA-256").digest(image).joinToString("") { "%02x".format(it) }
        assertEquals(hash, result.added.single().id)
        assertEquals(Platform.GBA, result.added.single().platform)
        assertEquals(listOf(ImportRejection.ZIP_NO_GAME, ImportRejection.SAVE_FILE), result.failed.map { it.reason })
        assertEquals(1, db.games().count())
    }

    @Test fun multiImport_dedupe_reasons() = runBlocking {
        val uris = listOf(
            file("ga-a.gb", gb(false, 1)), file("ga-b.gbc", gb(true, 2)), file("ga-c.gba", gba("GAT1", 3)),
            file("ga-d.nds", nds(4)), gbkZip("中文压缩包.zip", "测试卡带.gba", gba("GAZ1", 5)),
            Uri.fromFile(File(dir, "ga-e.gb.gz").apply { GZIPOutputStream(FileOutputStream(this)).use { it.write(gb(false, 6)) } }),
        )
        var lastProgress = 0 to 0
        val r = repo.importFiles(uris, onProgress = { i, n -> lastProgress = i to n })
        assertEquals(6 to 6, lastProgress)
        assertEquals("added ${r.added.map { it.title }}, failed ${r.failed.map { it.name to it.reason }}", 6, r.added.size)
        val byTitle = r.added.associateBy { it.title }
        assertEquals(Platform.GB, byTitle["ga-a"]?.platform)
        assertEquals(Platform.GBC, byTitle["ga-b"]?.platform)
        assertEquals(Platform.GBA, byTitle["ga-c"]?.platform)
        assertEquals(Platform.NDS, byTitle["ga-d"]?.platform)
        assertEquals(Platform.GBA, byTitle["测试卡带"]?.platform) // GBK-encoded zip entry name
        assertEquals(Platform.GB, byTitle["ga-e"]?.platform)
        // the user's files are still there
        uris.forEach { assertTrue(File(it.path!!).exists()) }

        // same content under another name = same game, not added twice (F-IMP-05)
        val again = repo.importFiles(listOf(file("renamed copy.gba", gba("GAT1", 3)), uris[0]))
        assertEquals(0, again.added.size)
        assertEquals(listOf("ga-c", "ga-a"), again.already)

        // rejection reasons (F-IMP-04); one bad file does not stop the others
        val bad = repo.importFiles(
            listOf(
                file("notes.txt", ByteArray(2000)), file("x.sav", ByteArray(32768)), file("y.7z", ByteArray(2000)),
                file("tiny.gb", ByteArray(64)), gbkZip("empty.zip", "readme.txt", ByteArray(20)), file("ok.gbc", gb(true, 9)),
                file("junk.bin", ByteArray(4096) { 7 }),
            ),
        )
        assertEquals(1, bad.added.size)
        assertEquals(
            "failed=${bad.failed} already=${bad.already} added=${bad.added}",
            listOf(
                ImportRejection.NOT_A_GAME, ImportRejection.SAVE_FILE, ImportRejection.ARCHIVE_UNSUPPORTED,
                ImportRejection.TOO_SMALL, ImportRejection.ZIP_NO_GAME, ImportRejection.INVALID,
            ),
            bad.failed.map { it.reason },
        )
        assertEquals(7, repo.games.first().size) // 6 from the first import + ok.gbc
    }

    @Test fun removeKeepsFavouriteAndCover_reimportRestores_userFileUntouched() = runBlocking {
        val src = file("ga-keep.gba", gba("GAK1", 11))
        val id = repo.importFiles(listOf(src)).added.single().id
        val copy = db.games().game(id)!!
        assertTrue("file:// sources cannot get a persisted grant, so the app keeps its own copy", copy.ownedCopy)
        assertTrue(File(copy.sourceUri!!).exists())

        repo.setFavorite(id, true)
        val png = File(dir, "cover.png").apply {
            FileOutputStream(this).use { Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366AA.toInt()) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        assertTrue(repo.setCustomCover(id, Uri.fromFile(png)))
        val coverFile = File(covers.dir, "$id.png")
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(coverFile.path, opts)
        assertEquals(640, maxOf(opts.outWidth, opts.outHeight)) // longest edge 640 (F-COV-02)
        assertFalse(repo.setCustomCover(id, file("not-an-image.png", ByteArray(100))))

        assertFalse(repo.rename(id, "   ")) // blank names are not saved (F-LIB-12)
        assertTrue(repo.rename(id, "改过的名字 v2"))
        assertEquals("改过的名字 v2", repo.games.first().single().title)

        repo.removeFromLibrary(listOf(id))
        assertTrue(repo.games.first().isEmpty())
        assertFalse("the app's own copy is deleted", File(copy.sourceUri!!).exists())
        assertTrue("the user's file is never deleted", File(src.path!!).exists())
        assertTrue("cover kept by content id", coverFile.exists())

        repo.importFiles(listOf(src))
        val back = repo.games.first().single()
        assertTrue(back.favorite)
        assertNotNull(back.coverPath)
        assertTrue(File(back.coverPath!!).exists())

        repo.resetCover(id)
        assertNull(repo.games.first().single().coverPath)
        assertFalse(coverFile.exists())
    }

    // ---- UI batch 3 follow-up: import safety and the "removed by the user" mark

    private val importer by lazy { RomImporter(ctx, db.games()) }
    private fun leftovers() = (File(ctx.cacheDir, "import").listFiles()?.size ?: 0) + (File(ctx.filesDir, "roms").listFiles { f -> f.name.endsWith(".part") }?.size ?: 0)

    @Test fun zipSafety_traversal_entryLimit_corrupt() = runBlocking {
        // Path traversal (D-047): refused on every Android version with its own message. Before Android 14 the app's
        // own entry-name check refuses it; from Android 14 the system's ZipPathValidator (kept on) refuses it first.
        val evil = gbkZip("evil.zip", "../../../../files/evil.gba", gba("GAE1", 31))
        val r1 = repo.importFiles(listOf(evil))
        assertEquals("failed ${r1.failed.map { it.name to it.reason }}", ImportRejection.UNSAFE_ARCHIVE_PATH, r1.failed.single().reason)
        assertTrue(r1.added.isEmpty())
        assertFalse(File(ctx.filesDir, "evil.gba").exists())
        assertFalse(File(ctx.dataDir, "files/evil.gba").exists() && File(ctx.dataDir, "files/evil.gba").length() > 0)
        // Too many entries (zip-bomb style archive): refused, nothing extracted; no exact cause among the four → "cannot be read safely".
        val many = File(dir, "many.zip")
        ZipOutputStream(FileOutputStream(many)).use { z ->
            for (i in 0..RomImporter.MAX_ZIP_ENTRIES) { z.putNextEntry(ZipEntry("f$i.txt")); z.write(1); z.closeEntry() }
        }
        assertEquals(ImportRejection.ARCHIVE_UNREADABLE, repo.importFiles(listOf(Uri.fromFile(many))).failed.single().reason)
        // Damaged archive: its own message.
        val good = File(dir, "good.zip").apply { ZipOutputStream(FileOutputStream(this)).use { z -> z.putNextEntry(ZipEntry("x.gba")); z.write(gba("GAX1", 32)); z.closeEntry() } }
        val broken = File(dir, "broken.zip").apply { writeBytes(good.readBytes().copyOf(good.length().toInt() / 2)) }
        assertEquals(ImportRejection.CORRUPT_ARCHIVE, repo.importFiles(listOf(Uri.fromFile(broken))).failed.single().reason)
        val broken2 = File(dir, "garbage.gz").apply { writeBytes(ByteArray(4096) { 3 }) }
        assertEquals(ImportRejection.CORRUPT_ARCHIVE, repo.importFiles(listOf(Uri.fromFile(broken2))).failed.single().reason)
        assertEquals(0, leftovers())
    }

    @Test fun gbaOver64MiB_tailDataIsReported() = runBlocking {
        val f = File(dir, "big.gba")
        FileOutputStream(f).use { out ->
            out.write(gba("GAB1", 41, 1 shl 20))
            val zeros = ByteArray(1 shl 20)
            repeat(63) { out.write(zeros) }          // up to 64 MiB
            out.write(ByteArray(4096) { 0x5A })      // real data past 64 MiB
        }
        val r = repo.importFiles(listOf(Uri.fromFile(f)))
        assertEquals(Platform.GBA_EXTENDED, r.added.single().platform)
        assertEquals(listOf("big.gba"), r.tailData)
        f.delete()
        Unit
    }

    @Test fun oldLargeGbaMatchesOnlyItsOwnCompleteImageEvenAfterRemoval() = runBlocking {
        val file = File(dir, "legacy.gba")
        val prefix = MessageDigest.getInstance("SHA-256")
        file.outputStream().use { out ->
            val mb = gba("GAX7", 73, 1 shl 20)
            repeat(64) { out.write(mb); prefix.update(mb); mb.fill(0) }
            out.write(0x55)
        }
        val old = prefix.digest().joinToString("") { "%02x".format(it) }
        val title = "Original title"
        db.games().upsertGame(GameEntity(old, title, file.name, Platform.GBA_EXTENDED.name, "GAX7",
            file.length(), file.absolutePath, 0L, null, false, ownedCopy = false))
        repo.setFavorite(old, true)
        val uri = Uri.fromFile(file)
        assertEquals(listOf(title), repo.importFiles(listOf(uri)).already)
        repo.removeFromLibrary(old)
        assertTrue(file.isFile)
        val zip = File(dir, "renamed.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("renamed.gba"))
            file.inputStream().use { it.copyTo(out) }
            out.closeEntry()
        }
        assertEquals(old, repo.importFiles(listOf(Uri.fromFile(zip))).added.single().id)
        assertTrue(db.games().prefs(old)!!.favorite)
        java.io.RandomAccessFile(file, "rw").use { it.seek(file.length() - 1); it.write(0x56) }
        val different = repo.importFiles(listOf(uri)).added.single().id
        assertTrue(different != old)
        assertTrue(db.games().prefs(different)?.favorite != true)
        repo.removeFromLibrary(listOf(old, different))
        Unit
    }

    @Test fun cancelLeavesNoHalfFiles_andKeepsWhatWasAdded() = runBlocking {
        val uris = (0 until 30).map { file("c$it.gba", gba("GC%02d".format(it), 100 + it, 512 * 1024)) }
        val sink = RomImporter.ReportSink()
        lateinit var job: kotlinx.coroutines.Job
        job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            importer.importFiles(uris, onProgress = { i, _ -> if (i == 6) job.cancel() }, sink = sink)
        }
        job.join()
        val partial = sink.partial!!
        assertTrue(partial.cancelled)
        assertEquals(5, partial.added.size)              // files 1–5 finished before the cancel
        assertEquals(5, db.games().count())               // and they stay in the library
        assertEquals(0, leftovers())                      // no temporary or half-written files
        val romFiles = File(ctx.filesDir, "roms").listFiles()!!.map { it.name.substringBefore('.') }.toSet()
        for (g in repo.games.first()) assertTrue(g.id in romFiles)   // every row has its file
    }

    @Test fun removedGamesStayOutOfAutomaticRescans_manualImportBringsThemBack() = runBlocking {
        val u = file("ga-removed.gba", gba("GAR1", 51))
        val id = repo.importFiles(listOf(u)).added.single().id
        repo.setFavorite(id, true)
        repo.removeFromLibrary(listOf(id))
        assertTrue(db.games().prefs(id)!!.removedByUser)
        // Automatic rescan (respects removals): skipped, the user's file untouched.
        val auto = importer.importFiles(listOf(u), respectRemoved = true)
        assertEquals(0, auto.added.size)
        assertEquals(1, auto.skippedRemoved)
        assertTrue(repo.games.first().isEmpty())
        assertTrue(File(u.path!!).exists())
        // Manual import: back, with the favourite, and the mark is cleared.
        val manual = repo.importFiles(listOf(u))
        assertEquals(1, manual.added.size)
        assertTrue(repo.games.first().single().favorite)
        assertFalse(db.games().prefs(id)!!.removedByUser)
    }
}
