// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class FilterRecoveryTest {
    private val cube = "LUT_1D_SIZE 2\n1 1 1\n0 0 0".toByteArray()
    private val id = MessageDigest.getInstance("SHA-256").digest(cube).joinToString("") { "%02x".format(it) }
    private fun record(ext: String = "cube", count: Int = cube.size) = ByteArrayOutputStream().also { buffer ->
        DataOutputStream(buffer).use {
            it.writeUTF(ext)
            it.writeUTF("Prism")
            it.writeInt(count)
            it.write(cube)
        }
    }.toByteArray()

    private fun read(bytes: ByteArray, full: Boolean = true) =
        FilterImports.readRecord(id, DataInputStream(bytes.inputStream()), full)

    @Test fun keepValidNameButRejectDamagedPayload() {
        val item = ImportedFilter(id, "Prism", false)
        val intact = record()
        assertEquals(item, read(intact)?.first)
        assertNotNull(read(intact)?.second?.lut)
        val damaged = intact.clone().also { it[it.lastIndex] = '1'.code.toByte() }
        assertEquals(item, read(damaged, false)?.first)
        assertNull(read(damaged))
        assertNull(read(intact.copyOf(intact.size - 1)))
        assertNull(read(intact + byteArrayOf(0)))
    }

    @Test fun brokenHeaderOrLengthIsRecoverableWithoutLargeAllocations() {
        assertNull(read(byteArrayOf(0)))
        assertNull(read(byteArrayOf(0, 1, -1)))
        assertNull(read(record(ext = "unknown")))
        assertNull(read(record(count = Int.MAX_VALUE)))
        assertNull(read(record(count = 0)))
    }

    @Test fun storageFailureDoesNotAuthorizeReplacement() {
        val failure = IOException("unavailable")
        val input = object : InputStream() {
            override fun read(): Int = throw failure
        }
        assertSame(failure, runCatching { FilterImports.readRecord(id, DataInputStream(input), true) }.exceptionOrNull())
    }

    @Test fun rejectedFormatDoesNotAuthorizeReplacementOfAnIntactPayload() {
        assertThrows(IllegalArgumentException::class.java) { read(record(ext = "gpl")) }
    }
}
