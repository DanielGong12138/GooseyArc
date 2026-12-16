// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-IMP-01 ~ F-IMP-06 rules on self-made header bytes (no data from any real game). */
class RomIdentifyTest {

    private fun gba(code: String = "GAT1", size: Int = 0x400): ByteArray {
        val b = ByteArray(size)
        "GATEST".toByteArray().copyInto(b, 0xA0)
        code.toByteArray().copyInto(b, 0xAC)
        b[0xB2] = 0x96.toByte()
        var chk = 0
        for (i in 0xA0..0xBC) chk -= b[i].toInt() and 0xFF
        b[0xBD] = ((chk - 0x19) and 0xFF).toByte()
        return b
    }

    private fun gb(cgb: Boolean): ByteArray {
        val b = ByteArray(0x400)
        "GATESTGB".toByteArray().copyInto(b, 0x134)
        if (cgb) b[0x143] = 0x80.toByte()
        var x = 0
        for (i in 0x134..0x14C) x = x - (b[i].toInt() and 0xFF) - 1
        b[0x14D] = (x and 0xFF).toByte()
        return b
    }

    private fun nds(): ByteArray {
        val b = ByteArray(0x400)
        "GATESTNDS".toByteArray().copyInto(b, 0)
        "GAT2".toByteArray().copyInto(b, 0x0C)
        val c = RomIdentify.crc16(b, 0, 0x15E)
        b[0x15E] = (c and 0xFF).toByte()
        b[0x15F] = (c shr 8).toByte()
        return b
    }

    @Test fun headersAreRecognised() {
        assertEquals(RomIdentify.Result(Platform.GBA, "GAT1", true), RomIdentify.identify(gba(), 256L shl 10, "bin", false))
        assertEquals(Platform.GB, RomIdentify.identify(gb(false), 32L shl 10, null, false)?.platform)
        assertEquals(Platform.GBC, RomIdentify.identify(gb(true), 64L shl 10, null, false)?.platform)
        assertEquals(RomIdentify.Result(Platform.NDS, "GAT2", true), RomIdentify.identify(nds(), 512L shl 10, null, false))
    }

    @Test fun gbaAbove32MiBIsExtended() {
        assertEquals(Platform.GBA_EXTENDED, RomIdentify.identify(gba(), 48L shl 20, "gba", false)?.platform)
        assertEquals(Platform.GBA, RomIdentify.identify(gba(), 32L shl 20, "gba", false)?.platform)
    }

    @Test fun brokenHeaderNeedsTrustedExtension() {
        val junk = ByteArray(0x400) { 7 }
        assertNull(RomIdentify.identify(junk, 64L shl 10, "gba", trustExtension = false)) // folder scan skips it
        assertEquals(RomIdentify.Result(Platform.GBA, null, false), RomIdentify.identify(junk, 64L shl 10, "gba", trustExtension = true))
        assertNull(RomIdentify.identify(junk, 64L shl 10, "bin", trustExtension = true))
        val bad = gba().also { it[0xBD] = (it[0xBD] + 1).toByte() } // complement off by one
        assertFalse(RomIdentify.isGba(bad))
    }

    @Test fun precheckReasons() {
        assertEquals(ImportRejection.ARCHIVE_UNSUPPORTED, ImportRules.precheck("game.7z", 10_000))
        assertEquals(ImportRejection.ARCHIVE_UNSUPPORTED, ImportRules.precheck("game.RAR", 10_000))
        assertEquals(ImportRejection.SAVE_FILE, ImportRules.precheck("game.sav", 32_768))
        assertEquals(ImportRejection.PATCH_FILE, ImportRules.precheck("fix.ips", 1_000))
        assertEquals(ImportRejection.STATE_FILE, ImportRules.precheck("slot.state", 1_000))
        assertEquals(ImportRejection.NOT_A_GAME, ImportRules.precheck("photo.JPG", 100_000))
        assertEquals(ImportRejection.NOT_A_GAME, ImportRules.precheck("app.apk", 100_000))
        assertEquals(ImportRejection.TOO_SMALL, ImportRules.precheck("tiny.gb", 64))
        assertNull(ImportRules.precheck("small.zip", 93)) // archives are measured after extraction
        assertNull(ImportRules.precheck("game.gba", 1L shl 20))
    }

    @Test fun titlesComeFromFileNames() {
        assertEquals("ga-series v1.2", ImportRules.titleOf("ga-series v1.2.gba"))
        assertEquals("game", ImportRules.titleOf("game.gb.gz"))
        assertEquals("测试卡带", ImportRules.titleOf("dir/测试卡带.zip"))
        assertEquals("noext", ImportRules.titleOf("noext"))
    }

    @Test fun extendedLengthsStayDistinctAndBounded() {
        for (size in listOf((32L shl 20) + 1, (47L shl 20) + 91, 64L shl 20, (64L shl 20) + 1, 96L shl 20)) {
            assertEquals(Platform.GBA_EXTENDED, RomIdentify.identify(gba(), size, "gba", false)?.platform)
        }
        assertEquals(96L shl 20, ImportRules.maxBytes(Platform.GBA))
        assertEquals(96L shl 20, ImportRules.maxBytes(Platform.GBA_EXTENDED))
        assertEquals(64L shl 20, ImportRules.maxBytes(Platform.GBA_EXTENDED, gba().apply { this[0xAC] = 'M'.code.toByte() }))
        assertEquals(1024L shl 20, ImportRules.maxBytes(Platform.NDS))
        assertEquals(Platform.NDS, RomIdentify.identify(nds(), (512L shl 20) + 73, "nds", false)?.platform)
    }

    @Test fun paddingDetection() {
        assertTrue(ImportRules.isPadding(byteArrayOf(0, -1, 0, -1), 4))
        assertFalse(ImportRules.isPadding(byteArrayOf(0, 1, 0), 3))
    }

    @Test fun versionsSortNaturally() {
        assertTrue(LibraryEngine.compareVersions("v1.10", "v1.2") > 0)
        assertTrue(LibraryEngine.compareVersions("v2.0", "v1.9.9") > 0)
        assertTrue(LibraryEngine.compareVersions(null, "v0.1") < 0)
        assertEquals(0, LibraryEngine.compareVersions("v1.0", "v1.0"))
    }

    @Test fun seriesPanelOrder() {
        fun g(id: String, t: String, played: Long?) = Game(id, t, Platform.GBA, null, 1, 0, played, false, false, false)
        val all = listOf(g("a", "Goose v1.0", null), g("b", "Goose v1.2", null), g("c", "Goose v1.1", 5), g("d", "Other", null))
        val key = all[0].seriesKey
        // the played one first, then the higher version (S02-09: v1.2, v1.1, v1.0 when none was played)
        assertEquals(listOf("c", "b", "a"), LibraryEngine.seriesMembers(all, key).map { it.id })
        val excluded = all.map { if (it.id == "b") it.copy(excludeFromSeries = true) else it }
        assertEquals(listOf("c", "a"), LibraryEngine.seriesMembers(excluded, key).map { it.id })
    }

    @Test fun unsafeArchiveEntryPaths() {
        for (n in listOf("../evil.gba", "a/../../b.gba", "..\\x.gba", "/data/x.gba", "C:/x.gba", "c:\\x.gba")) assertTrue(n, ImportRules.isUnsafeEntryPath(n))
        for (n in listOf("game.gba", "dir/game.gba", "a..b.gba", "dir/..game.gba", "测试卡带.gba")) assertFalse(n, ImportRules.isUnsafeEntryPath(n))
    }
}
