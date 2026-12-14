// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.BackupSource
import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.VaultItem
import xyz.goosegba.arc.core.gamedata.newStateHeader
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.FileTree
import java.io.File

/** E2-E space statistics and integrity check (owner items 20, 21). Synthetic data only. */
class HealthTest : BackupFixture() {
    private val pubRoot get() = File(base, "pub")
    private fun tree() = FileTree(pubRoot)
    private fun checker(tree: FileTree? = tree()) = IntegrityChecker(gamedata, core, tree) { current }
    private fun sync() { core.engine.drain() }

    @org.junit.Before fun listen() { xyz.goosegba.arc.core.gamedata.DataEvents.listener = { core.onPrivateChanged(it) } }

    // ---- 21. space ----

    @Test fun t21_space_eachFileCountedOnce_privateAndPublicApart() {
        seed(); sync()
        val files = File(base, "app-files").apply { mkdirs() }
        // the app's private layout: gamedata under files/, plus a reserve file and a full backup
        gamedata.copyRecursively(File(files, "gamedata"))
        File(files, "gamedata/$idA/states/.reserve-5").writeBytes(ByteArray(4096))
        File(files, "backups").mkdirs(); File(files, "backups/GooseyArc-Backup_1.gabackup").writeBytes(ByteArray(1000))
        val cache = File(base, "app-cache").apply { mkdirs() }; File(cache, "x.tmp").writeBytes(ByteArray(77))
        val r = Space.measure(mapOf("files" to files, "cache" to cache), tree(), privateFree = 123)

        val walkedPrivate = (files.walkTopDown() + cache.walkTopDown()).filter { it.isFile }.sumOf { it.length() }
        assertEquals("every private file in exactly one group", walkedPrivate, r.privateTotal)
        assertEquals(pubRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }, r.publicTotal)
        assertEquals(8192L * 2, r.line(SpaceGroup.SAV)!!.privateBytes)
        assertEquals(8192L * 2, r.line(SpaceGroup.SAV)!!.publicBytes)
        assertEquals(4096L, r.line(SpaceGroup.RESERVE)!!.privateBytes)
        assertEquals(0L, r.line(SpaceGroup.RESERVE)!!.publicBytes)
        assertEquals(1000L, r.line(SpaceGroup.FULL_BACKUPS)!!.privateBytes)
        assertEquals(77L, r.line(SpaceGroup.TEMP)!!.privateBytes)
        assertEquals(1, r.line(SpaceGroup.SETTINGS)!!.privateFiles) // cheats of game A
        assertTrue(r.publicCounted)
        assertEquals(123L, r.privateFree)

        // a root given by a non-canonical path (on Android /data/user/0 is a link to /data/data): same groups
        val viaLink = Space.measure(mapOf("files" to File(base, "app-cache/../app-files")), null)
        assertEquals(8192L * 2, viaLink.line(SpaceGroup.SAV)!!.privateBytes)
        assertEquals(1000L, viaLink.line(SpaceGroup.FULL_BACKUPS)!!.privateBytes)

        val noTree = Space.measure(mapOf("files" to files), null)
        assertFalse(noTree.publicCounted)
        assertEquals(0L, noTree.publicTotal)
        assertNull(noTree.publicFree)
    }

    @Test fun publicGroupsAndTestDataApart() {
        assertEquals(SpaceGroup.TEST_DATA, Space.publicGroup("_Test/run-1/Saves/GBA/x/game.sav"))
        assertEquals(SpaceGroup.VAULT, Space.publicGroup("SaveStates/GBA/x/vault-meta.txt"))
        assertEquals(SpaceGroup.RESUME, Space.publicGroup("SaveStates/GBA/x/resume.gadevstate"))
        assertEquals(SpaceGroup.STATES, Space.publicGroup("SaveStates/GBA/x/slot-1.gadevstate"))
        assertEquals(SpaceGroup.ROMS, Space.publicGroup("ROMs/a.gba"))
        assertEquals(SpaceGroup.APP_DATA, Space.publicGroup("Saves/GBA/x/game.json"))
        assertEquals(SpaceGroup.SETTINGS, Space.privateGroup("files", "gamedata/x/prefs"))
        assertEquals(SpaceGroup.OTHER, Space.privateGroup("files", "gamedata/x"))
        assertEquals(SpaceGroup.APP_DATA, Space.privateGroup("databases", "gooseyarc.db"))
    }

    // ---- 20. integrity ----

    @Test fun t20_cleanData_allOk_exceptTestCoreUnverified() {
        seed(); sync()
        val items = checker().checkAll()
        assertTrue(items.none { it.status == HealthStatus.ERROR || it.status == HealthStatus.WARN })
        val states = items.filter { it.kind == HealthKind.STATE }
        assertEquals(2, states.size)
        assertTrue("MockCore saves are never verified", states.all { it.status == HealthStatus.UNVERIFIED && it.reason == HealthReason.TEST_CORE })
        assertTrue(items.count { it.kind == HealthKind.PUBLIC_COPY && it.status == HealthStatus.OK } >= 5)
    }

    @Test fun t20_findsEveryKindOfProblem() {
        seed(); sync()
        val a = store(idA)
        // damaged main state file: the last good copy is used
        a.slots.save(1, newStateHeader(idA, "Pocket Quest", Platform.GBA, mock), ByteArray(3000) { 5 }, byteArrayOf(5))
        sync()
        File(gamedata, "$idA/states/slot-1.gadevstate").writeBytes(ByteArray(64))
        // SAV backup whose content no longer matches its description
        a.backups.list().single().file.writeBytes(ByteArray(8192) { 7 })
        // a public recovery copy changed behind our back, another one missing
        val pubSav = core.mappings.publicPath(store(idB).sav.file)!!
        File(pubRoot, pubSav).writeBytes(ByteArray(8192) { 1 })
        File(pubRoot, core.mappings.publicPath(File(gamedata, "$idA/states/slot-2.gadevstate"))!!).delete()
        // a locked save that changed
        val item2 = a.vaultItems().filterIsInstance<VaultItem.State>().single { it.slot == 2 }
        a.vault.lock(item2.id, "0".repeat(64))
        // SAV size different from what the core reported
        store(idB).sav.rememberReportedSize(4096)

        val items = checker().checkAll()
        fun has(kind: HealthKind, reason: HealthReason) = items.any { it.kind == kind && it.reason == reason }
        assertTrue(has(HealthKind.STATE, HealthReason.FALLBACK_USED))
        assertTrue(has(HealthKind.SAV_BACKUP, HealthReason.CORRUPT))
        assertTrue(has(HealthKind.PUBLIC_COPY, HealthReason.PUBLIC_DIFFERS))
        assertTrue(has(HealthKind.PUBLIC_COPY, HealthReason.PUBLIC_MISSING))
        assertTrue(has(HealthKind.VAULT, HealthReason.LOCK_CHANGED))
        assertTrue(has(HealthKind.SAV, HealthReason.SIZE_MISMATCH))
        assertEquals(HealthStatus.ERROR, items.sortedWith(IntegrityChecker.order).first().status)
        // read only: nothing was repaired
        assertEquals(64L, File(gamedata, "$idA/states/slot-1.gadevstate").length())
    }

    @Test fun t20_realCoreStates_comparedWithTheCoreHere() {
        val real = CoreStamp("mgba", "mGBA", "0.10.5", 1, false)
        store(idA).slots.save(3, newStateHeader(idA, "Pocket Quest", Platform.GBA, real), ByteArray(100), byteArrayOf(1))
        current = null
        assertEquals(HealthReason.NO_CORE_HERE, checker(null).checkGame(idA).single { it.kind == HealthKind.STATE }.reason)
        current = real.copy(version = "0.11.0")
        assertEquals(HealthReason.OTHER_CORE, checker(null).checkGame(idA).single { it.kind == HealthKind.STATE }.reason)
        current = real
        assertEquals(HealthStatus.OK, checker(null).checkGame(idA).single { it.kind == HealthKind.STATE }.status)
        assertEquals(HealthReason.NOT_GRANTED, checker(null).checkAll().first().reason)
    }

    @Test fun t20_damagedContinuePointAndVaultMeta() {
        seed(); sync()
        val a = store(idA)
        a.resume.file.parentFile.mkdirs(); a.resume.file.writeBytes(ByteArray(50))
        a.vault.dir.mkdirs(); a.vault.metaFile.writeText("broken line\nx=1\n")
        a.backups.create(sav(3), BackupSource.START)
        val items = checker().checkGame(idA)
        assertTrue(items.any { it.kind == HealthKind.RESUME && it.reason == HealthReason.DAMAGED })
        assertTrue(items.any { it.kind == HealthKind.VAULT && it.reason == HealthReason.BAD_META })
    }
}
