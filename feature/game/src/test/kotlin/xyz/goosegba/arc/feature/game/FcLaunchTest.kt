// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomDigest
import xyz.goosegba.arc.engine.api.CoreResult

class FcLaunchTest {
    private fun image() = ByteArray(16400).apply {
        "NES\u001a".toByteArray().copyInto(this)
        this[4] = 1
        this[6] = 2
        this[16] = 42
    }

    private fun id(bytes: ByteArray) = RomDigest.read(bytes.inputStream(), Platform.FC, bytes.size.toLong()).full

    @Test fun changedOrInvalidImagesNeverReachTheStoredCartridgesCore() {
        val original = image()
        val key = id(original)
        val bytes = original.size.toLong()
        fun reject(src: ByteArray, identity: String?, size: Long = bytes) {
            assertEquals(CoreResult.INVALID, loadFc(src.inputStream(), size, identity) { error("unexpected load") })
        }
        reject(original, null)
        reject(original, key, bytes + 1)
        reject(original.clone().apply { this[16]++ }, key)
        val invalid = original.clone().apply { this[6] = 0x52 }
        reject(invalid, id(invalid))
        reject(original.copyOf(original.size - 1), key)
        reject(original + 1.toByte(), key)
    }

    @Test fun evenAProviderChangingAtEofCannotSwapTheValidatedCart() {
        val original = image()
        val provider = original.clone()
        val input = object : ByteArrayInputStream(provider) {
            override fun read(): Int = super.read().also { if (it < 0) provider[16]++ }
        }
        val result = loadFc(input, original.size.toLong(), id(original)) { loaded ->
            assertEquals(43, provider[16].toInt())
            assertArrayEquals(original, loaded)
            CoreResult.NO_MEMORY
        }
        assertEquals(CoreResult.NO_MEMORY, result)
        assertEquals(CoreResult.OK, loadFc(original.inputStream(), 0L, id(original)) { CoreResult.OK })
    }
}
