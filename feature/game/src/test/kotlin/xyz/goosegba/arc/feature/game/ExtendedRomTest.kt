// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.security.MessageDigest
import java.nio.ByteBuffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomDigest

class ExtendedRomTest {
    @Test fun regularFilesAndProviderSlicesMustAgreeWithTheLibrary() {
        for ((platform, bytes) in listOf(
            Platform.GB to 32777L, Platform.GBC to 65536L,
            Platform.GBA to (13L shl 20) + 7, Platform.GBA_EXTENDED to (96L shl 20),
            Platform.NDS to (128L shl 20) + 197,
        )) {
            assertTrue(validLaunchSize(platform, bytes, bytes))
            assertTrue(validLaunchSize(platform, 0, bytes))
            assertFalse(validLaunchSize(platform, bytes, bytes + 1))
            assertFalse(validLaunchSize(platform, bytes, bytes - 1))
            assertFalse(validLaunchSize(platform, bytes, -1))
        }
        assertFalse(validLaunchSize(Platform.GBA_EXTENDED, 0, (96L shl 20) + 1))
        assertFalse(validLaunchSize(Platform.GB, 0, (8L shl 20) + 1))
    }

    @Test fun onlyExtendedCartridgesCanConsultLegacyBindings() {
        val data = ByteBuffer.allocateDirect(RomDigest.PREFIX.toInt() + 1)
        fun check(platform: Platform, expectLegacy: Boolean) {
            val result = RomDigest.read(data, platform)
            var asked = false
            val accepted = matchesLibraryRom(result, result.full) { asked = true; false }
            if (expectLegacy) {
                assertTrue(asked)
                assertFalse(accepted)
            } else {
                assertFalse(asked)
                assertTrue(accepted)
            }
        }
        check(Platform.NDS, false)
        check(Platform.GBA_EXTENDED, true)
        data.limit(RomDigest.PREFIX.toInt())
        check(Platform.GBA_EXTENDED, true)
    }

    @Test fun sameLengthReplacementBelowLegacyBoundaryCannotInheritSave() {
        val image = ByteArray(Platform.GBA_STANDARD_MAX_BYTES.toInt() + 1)
        val id = MessageDigest.getInstance("SHA-256").digest(image).joinToString("") { "%02x".format(it) }
        fun matches() = matchesLibraryRom(RomDigest.read(ByteBuffer.wrap(image), Platform.GBA_EXTENDED), id) {
            error("No legacy save key is valid for this length")
        }
        assertTrue(matches())
        image[image.lastIndex] = 1
        assertFalse(matches())
    }
}
