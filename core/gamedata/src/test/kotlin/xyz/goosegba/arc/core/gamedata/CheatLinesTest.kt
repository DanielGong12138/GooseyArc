// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.CheatLines.Check
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind

class CheatLinesTest {
    @Test fun fcKeepsGameGenieAndRawSeparateFromEachOtherAndOtherPlatforms() {
        val genie = Kind.FC_GAME_GENIE
        val raw = Kind.FC_RAW
        assertEquals(Check.Ok(genie, listOf("APZLGI", "TYEOXUKS")), CheatLines.check(genie, "apz-lgi\nTYEO-XUKS"))
        assertEquals(Check.Ok(raw, listOf("0000:02", "1FFF:AA:BB", "6000:FF", "FFFF:00")),
            CheatLines.check(raw, "0000 02\n1fff : aa : bb\n6000：ff\nffff:00"))
        for (text in listOf("APZLG", "APZLGIY", "APZ-LG1", "0000:12", "APZLGI\n".repeat(129)))
            assertTrue(CheatLines.check(genie, text) is Check.Bad)
        for (text in listOf("2000:01", "5FFF:01", "FFFF:0001", "APZLGI", "0000:01\n".repeat(129)))
            assertTrue(CheatLines.check(raw, text) is Check.Bad)
        assertEquals(listOf("0010:CD", "0011:AB"), MemorySearch.fcRaw(16, 0xabcd, 16))
        val cheat = Cheat("FC", raw.name, "6000:FF", false)
        assertEquals(raw, CheatLines.storedKind(genie, cheat))
        assertEquals(null, CheatLines.storedKind(Kind.GBA_AUTO, cheat))
        assertEquals(null, CheatLines.storedKind(genie, cheat.copy(format = "AUTO")))
        assertTrue(genie.needsCoreCheck && raw.needsCoreCheck)
    }

    @Test fun gbaAutoKeepsTheWriteWidthAndDefersEncodedActionsToTheCore() {
        assertEquals(Check.Ok(Kind.GBA_RAW, listOf("0200000A:00FF", "03000002:7A")),
            CheatLines.check(Kind.GBA_AUTO, "0200000a  00ff\r\n03000002 : 7a"))
        val long = "02000010 0000002A"
        // ASSERTION-CHANGE: the same 8+8 pair means a byte in GS or a word in RAW.
        // Reject automatic selection, and still require both explicit formats to preserve their width.
        assertEquals(Check.Ambiguous(1), CheatLines.check(Kind.GBA_AUTO, long))
        assertEquals(Check.Ambiguous(2), CheatLines.check(Kind.GBA_AUTO, "\n03000030 00000001"))
        assertEquals(Check.Ok(Kind.GBA_GS_V12_RAW, listOf(long)), CheatLines.check(Kind.GBA_GS_V12_RAW, long))
        val action = "22000010 0000002A"
        assertEquals(Check.Ok(Kind.GBA_AUTO, listOf(action)), CheatLines.check(Kind.GBA_AUTO, action))
        assertEquals(Check.Ok(Kind.GBA_RAW, listOf("02000010:0000002A")), CheatLines.check(Kind.GBA_RAW, long))
        assertEquals(Check.Bad(3, long), CheatLines.check(Kind.GBA_AUTO, "02000010:01\n\n$long"))
        assertTrue(CheatLines.check(Kind.GBA_AUTO, "0203FFFF 0001") is Check.Bad)
        assertTrue(CheatLines.check(Kind.GBA_AUTO, "08000000:01") is Check.Bad)
    }

    @Test fun cbPreservesActionAndOperandOrderIncludingSplitParameters() {
        val input = "72000020 0001\n32000024\t00ab\n42000030 0000\n0001 0003 0008"
        val canonical = listOf("72000020 0001", "32000024 00AB", "42000030 0000", "00010003 0008")
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_CB)) {
            assertEquals(Check.Ok(Kind.GBA_CB, canonical), CheatLines.check(kind, input))
            assertEquals(Check.Bad(5, "03000000:01"), CheatLines.check(kind, "$input\n03000000:01"))
        }
        assertTrue(Kind.GBA_CB.needsCoreCheck)
        assertTrue(CheatLines.check(Kind.GBA_CB, "32000010 0001\n".repeat(129)) is Check.Bad)
    }

    @Test fun groupedPastePreservesGbaFormatWidthAndFirstCondition() {
        val auto = Kind.GBA_AUTO
        val grouped = "7200 0020 0001+3200 0024 00ab\n４２００　００３０ 0000\n0001 0003 0008"
        val cb = Check.Ok(Kind.GBA_CB, listOf("72000020 0001", "32000024 00AB", "42000030 0000", "00010003 0008"))
        for (kind in listOf(auto, Kind.GBA_CB)) assertEquals(cb, CheatLines.checkInput(kind, grouped))
        val word = "0200 0010 0000 002A"
        assertEquals(Check.Ambiguous(1), CheatLines.checkInput(auto, word))
        assertEquals(Check.Ok(Kind.GBA_RAW, listOf("02000010:0000002A", "03000021:FF")),
            CheatLines.checkInput(auto, "0200 0010 : 0000 002a\n0300 0021 ff"))
        for (kind in listOf(Kind.GBA_V12, Kind.GBA_V3, Kind.GBA_GS_V12, Kind.GBA_GS_V12_RAW,
                Kind.GBA_AR_V3, Kind.GBA_AR_V3_RAW)) {
            val canonical = Check.Ok(kind, listOf("43672D3B 9656ADF0"))
            for (text in listOf("4367 2d3b 9656 adf0", "4367 2d3b 9656adf0", "43672d3b 9656 adf0")) {
                assertEquals(canonical, CheatLines.checkInput(kind, text))
                assertTrue(CheatLines.check(kind, text) is Check.Bad)
            }
        }
        assertTrue(CheatLines.check(auto, "7200 0020 0001") is Check.Bad)
        for (bad in listOf("320 00024 00ab", "3200 0024 00 ab", "3200 0024 0001 00ab", "3200 0024 00ab+"))
            assertTrue(bad, CheatLines.checkInput(Kind.GBA_CB, bad) is Check.Bad)
    }

    @Test fun gbaBlockAndGroupPayloadsStayInTheirOriginalDialect() {
        val cb = listOf("72000230 0001", "52000201 0004", "91234567 89AB", "CDEF0000 0000", "32000210 00CC")
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_CB)) {
            assertEquals(Check.Ok(Kind.GBA_CB, cb), CheatLines.check(kind,
                "72000230 0001 + 52000201 0004\n9123 4567 89ab\ncdef00000000\n3200021000cc"))
        }
        val gs = listOf("30000004 020013F0", "02000020 02000040", "02000050 00000000")
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_V12, Kind.GBA_GS_V12_RAW)) {
            assertEquals(Check.Ok(kind, gs), CheatLines.check(kind, "30000004 020013f0\n0200002002000040+02000050 00000000"))
        }
    }

    @Test fun pastedProgramsKeepActionsAndRoundTripWithoutReinterpretingStoredText() {
        val cb = "７４０００１３０\u00a0０３ＦＥ＋42000110　0012\u20280002\u202f0003 0004\n3200011c：00ａ１"
        val lines = listOf("74000130 03FE", "42000110 0012", "00020003 0004", "3200011C 00A1")
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_CB)) {
            assertEquals(Check.Ok(Kind.GBA_CB, lines), CheatLines.checkInput(kind, "\uFEFF$cb"))
            assertTrue(CheatLines.check(kind, cb) is Check.Bad)
        }
        val entries = listOf(
            Kind.GBA_AUTO to cb, Kind.GBA_RAW to "０２０２５９５Ｅ：０３Ｅ７",
            Kind.GBA_V12 to "22002758　0098967F", Kind.GBA_V3 to "04202758\u00a00098967f",
            Kind.GBA_GS_V12_RAW to "２２００２７５８ 0098967F", Kind.GBA_GS_V12 to "43672D3B\u202f9656ADF0",
            Kind.GBA_AR_V3_RAW to "00200120 000000ＦＦ＋18200120 00000001\u202900200140 00000011",
            Kind.GBA_AR_V3 to "C573BD97　D19015C3"
        )
        for ((kind, text) in entries) {
            val parsed = CheatLines.checkInput(kind, text) as Check.Ok
            val saved = Cheat("test", parsed.kind.name, parsed.lines.joinToString("\n"), true)
            val recovered = requireNotNull(CheatLines.storedKind(Kind.GBA_AUTO, saved))
            assertEquals(parsed, CheatLines.check(recovered, saved.code))
        }
        assertEquals(Check.Ambiguous(1), CheatLines.checkInput(Kind.GBA_AUTO, "０２００００１０　00000001"))
        assertTrue(CheatLines.checkInput(Kind.GBA_CB, "３２００\u200B００１０ 000A") is Check.Bad)
        assertTrue(CheatLines.checkInput(Kind.GBA_CB, "３２００００１０ 000A＋＋32000011 000B") is Check.Bad)
    }

    @Test fun sameLengthDoesNotOverrideManualDialect() {
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_V12, Kind.GBA_V3, Kind.GBA_GS_V12,
                Kind.GBA_GS_V12_RAW, Kind.GBA_AR_V3, Kind.GBA_AR_V3_RAW)) {
            assertTrue(kind.needsCoreCheck)
            assertEquals(Check.Ok(kind, listOf("12345678 ABCD1234")), CheatLines.check(kind, "12345678abcd1234"))
            assertTrue(CheatLines.check(kind, "12345678 1234\n12345678 00000000") is Check.Bad)
            assertTrue(CheatLines.check(kind, "12345678 12345678\n".repeat(129)) is Check.Bad)
        }
    }

    @Test fun joinedGbaCommandsKeepOrderAndPhysicalErrorLines() {
        val cb = listOf("74000130 03FE", "42000110 0012", "00020003 0004", "3200011C 00A1")
        assertEquals(Check.Ok(Kind.GBA_CB, cb), CheatLines.check(Kind.GBA_AUTO,
            "74000130:03fe + 42000110：0012\r\n0002 0003 0004+3200011c00a1"))
        assertEquals(Check.Ok(Kind.GBA_CB, cb), CheatLines.check(Kind.GBA_CB,
            cb.joinToString("+") { it.replace(" ", " 0000") }))
        assertTrue(CheatLines.check(Kind.GBA_CB, "32000010 000100AB") is Check.Bad)
        assertEquals(Check.Bad(2, ""), CheatLines.check(Kind.GBA_AUTO, "32000010 0001\n32000012 0002+"))
        assertTrue(CheatLines.check(Kind.GBA_AUTO, "32000010 0001++32000012 0002") is Check.Bad)
        assertTrue(CheatLines.check(Kind.GBA_AUTO, "08000000:12345678") is Check.Bad)
        assertEquals(Check.Ok(Kind.GBA_RAW, listOf("02000021:ABCD", "02000023:1234BEEF")),
            CheatLines.check(Kind.GBA_AUTO, "02000021:abcd+02000023:1234beef"))
        assertEquals(Check.Ok(Kind.GBA_AR_V3_RAW, listOf("0A400130 000003FE", "84200120 00000001")),
            CheatLines.check(Kind.GBA_AR_V3_RAW, "0a400130:000003fe+8420012000000001"))
        assertEquals(null, CheatLines.storedKind(Kind.GBA_AUTO, Cheat("old", "AUTO", "02000010:AB+02000012:CD", true)))
    }

    @Test fun storedFormatsCannotCrossPlatformsOrReactivateOldFreeText() {
        val entry = Cheat("test", "AUTO", "32000010 0001", true)
        assertEquals(null, CheatLines.storedKind(Kind.GBA_AUTO, entry))
        assertEquals(Kind.GBA_RAW, CheatLines.storedKind(Kind.GBA_AUTO, entry.copy(code = "02000010:01")))
        assertEquals(Kind.GB_GAMESHARK, CheatLines.storedKind(Kind.GB_GAMESHARK, entry.copy(code = "016318C0")))
        for (kind in Kind.entries) {
            val c = entry.copy(format = kind.name)
            assertEquals(kind, CheatLines.storedKind(kind, c))
            if (kind.gba) {
                assertEquals(null, CheatLines.storedKind(Kind.GB_GAMESHARK, c))
                assertEquals(null, CheatLines.storedKind(Kind.NDS_AR, c))
            } else assertEquals(null, CheatLines.storedKind(Kind.GBA_AUTO, c))
        }
    }

    @Test fun ndsCheckedPrograms() {
        val k = Kind.NDS_AR
        val line = "22001000 000000af"
        assertTrue(k.needsCoreCheck)
        assertEquals(Check.Ok(k, listOf("94000130 FFFE0000", line.uppercase(), "D2000000 00000000")),
            CheatLines.check(k, "94000130FFFE0000\n22001000 ： 000000af\nd2000000:00000000"))
        val nested = "94000130 FFFE0000\n".repeat(16) + "$line\n" + "D0000000 00000000\n".repeat(16)
        assertTrue(CheatLines.check(k, nested) is Check.Ok)
        assertTrue(CheatLines.check(k, "94000136 FFFE0000\n$nested") is Check.Bad)
        assertTrue(CheatLines.check(k, "$line\n".repeat(128)) is Check.Ok)
        assertEquals(Check.Ok(k, listOf(line.uppercase())), CheatLines.check(k, line.replace(" ", "  ")))
        assertTrue(CheatLines.check(k, "94000130 FFFE0000\n$line\nD2000000 00000000") is Check.Ok)
        for (bad in listOf("02000001 00000000","24000130 00000000","22000000 00000100","12400000 00000000",
                "C0000000 FFFFFFFF", "94000130 FFFE0000\n$line","$line\nD0000000 00000000", "$line\n".repeat(129),
                "22001000:00000af", "22001000::000000af", "22001000000000af0", "22001000 000000af+"))
            assertTrue(bad, CheatLines.check(k, bad) is Check.Bad)
    }
    @Test fun gbaRaw_widthsAndWorkRamOnly() {
        assertEquals(Check.Ok(Kind.GBA_RAW, listOf("02000010:63")), CheatLines.check(Kind.GBA_RAW, " 02000010:63 \n\n"))
        assertTrue(CheatLines.check(Kind.GBA_RAW, "02000010:0063\n0203FFFC:12345678\n03007FFF:01") is Check.Ok)
        assertEquals("lower case is normalised", Check.Ok(Kind.GBA_RAW, listOf("0200ABCD:FF")), CheatLines.check(Kind.GBA_RAW, "0200abcd:ff"))
        for (bad in listOf("02000010:063", "2000010:63", "02000010=63", "08000000:63", "04000000:00", "0E000000:01", "0203FFFE:12345678", "03008000:01", "02000010:63 ; x"))
            assertTrue(bad, CheatLines.check(Kind.GBA_RAW, bad) is Check.Bad)
        assertEquals(Check.Bad(2, "0800:1"), CheatLines.check(Kind.GBA_RAW, "02000000:01\n0800:1"))
        assertEquals(Check.Empty, CheatLines.check(Kind.GBA_RAW, " \n "))
    }

    @Test fun gbGameShark_type01_workRamOnly() {
        assertTrue(CheatLines.check(Kind.GB_GAMESHARK, "016318C0") is Check.Ok)
        assertTrue(CheatLines.check(Kind.GB_GAMESHARK, "01FFFFDF") is Check.Ok)
        for (bad in listOf("006318C0", "916318C0", "016300A0", "0163FFFF", "016318C", "016318C0F", "ABC-DEF-GHI", "02000010:63"))
            assertTrue(bad, CheatLines.check(Kind.GB_GAMESHARK, bad) is Check.Bad)
    }

    @Test fun memorySearchOutputIsAccepted() {
        // the memory search page offers codes in these formats; they must pass the check
        assertTrue(CheatLines.check(Kind.GBA_RAW, MemorySearch.gbaRaw(0x02000000, 0x10, 99, 32)) is Check.Ok)
        assertTrue(CheatLines.check(Kind.GBA_RAW, MemorySearch.gbaRaw(0x02000000, 0x10, 99, 8)) is Check.Ok)
        assertTrue(CheatLines.check(Kind.GB_GAMESHARK, MemorySearch.gbGameShark(0xC000, 0x18, 0x1234, 16).joinToString("\n")) is Check.Ok)
    }
}
