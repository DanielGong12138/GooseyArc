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

/** Shared set-up of the backup (E2-A) and restore (E2-B) tests on the JVM. */
abstract class BackupFixture {
    protected lateinit var base: File
    protected lateinit var gamedata: File
    protected lateinit var covers: File
    protected lateinit var core: StorageCore
    protected val games = HashMap<String, GameRef>()
    protected val idA = "a".repeat(12) + "1".repeat(52)
    protected val idB = "b".repeat(12) + "2".repeat(52)
    protected val mock = CoreStamp("mock", "MockCore", "1", 1, true)
    protected var current: CoreStamp? = mock
    protected val app = AppInfo("xyz.goosegba.arc.test", "0.test", 1, "test")

    @Before fun setUp() {
        base = Files.createTempDirectory("gabak").toFile()
        gamedata = File(base, "gamedata"); covers = File(base, "covers").apply { mkdirs() }
        games[idA] = GameRef(idA, "Pocket Quest", Platform.GBA, "mock", true)
        games[idB] = GameRef(idB, "Star Racer", Platform.GBA, "mock", true)
        core = newCore()
    }

    protected fun newCore() = StorageCore(File(base, "storage"), gamedata, { games[it] }, { FileTree(File(base, "pub").apply { mkdirs() }) },
        extra = listOf(xyz.goosegba.arc.core.storage.DirMapping("Covers", covers, { it.name.endsWith(".png") })))

    @After fun tearDown() { DataEvents.listener = null; base.deleteRecursively() }

    protected fun store(id: String) = GameDataStore(gamedata, id)
    protected fun sav(n: Int) = ByteArray(8192) { (it * n + n).toByte() }
    protected fun png(n: Int) = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10) + ByteArray(200) { n.toByte() }

    protected fun seed() {
        store(idA).sav.write(sav(1))
        store(idA).slots.save(1, newStateHeader(idA, "Pocket Quest", Platform.GBA, mock), ByteArray(3000) { 1 }, byteArrayOf(1))
        store(idA).slots.save(2, newStateHeader(idA, "Pocket Quest", Platform.GBA, mock), ByteArray(3000) { 2 }, byteArrayOf(2))
        store(idA).backups.create(sav(9), BackupSource.MANUAL)
        store(idA).cheats.let { File(gamedata, "$idA/cheats").writeText("code=1") }
        store(idB).sav.write(sav(2))
        core.export("Collections/library.json", "{\"format\":\"gooseyarc-library\",\"games\":[]}".toByteArray())
        core.export("Notes/GBA/Pocket Quest_aaaaaaaaaaaa/notes.json", "{\"format\":\"gooseyarc-notes\",\"gameId\":\"$idA\",\"notes\":[]}".toByteArray())
        File(covers, "$idA.png").writeBytes(png(3))
    }

    protected fun backup(chosen: Set<Category> = Category.selectable.toSet(), out: OutputStream? = null, faults: (String) -> Unit = {}): Pair<File, CollectResult> {
        val f = File(base, "out-${System.nanoTime()}.gabackup")
        val o = out ?: f.outputStream()
        val r = BackupWriter(o, app, 1_796_000_000_000L, faults).use { w ->
            BackupCollector(core, gamedata, covers, null) { current }.collect(w, chosen)
        }
        o.close()
        return f to r
    }

    protected fun stage(f: File, limits: ReadLimits = ReadLimits()) = f.inputStream().use { BackupReader.stage(it, File(base, "staging"), limits = limits) }
    protected fun staged(f: File) = (stage(f) as ReadResult.Ok).staged

    protected fun snapshot(): Map<String, String> = (gamedata.walkTopDown() + covers.walkTopDown()).filter { it.isFile && !it.name.startsWith(".") }
        .associate { it.relativeTo(base).invariantSeparatorsPath to xyz.goosegba.arc.core.gamedata.sha256(it.readBytes()) }

    protected fun uninstall() { gamedata.deleteRecursively(); covers.deleteRecursively(); covers.mkdirs(); File(base, "storage").deleteRecursively(); games.clear(); core = newCore() }
}
