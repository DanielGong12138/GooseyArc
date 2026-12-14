// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.model.Platform

/**
 * D-133 round 2: large snapshots (NDS, ~19 MB) are stored deflated; small ones exactly as before. Synthetic data only.
 */
class StateCompressionTest {
    private val melon = CoreStamp("melonds", "melonDS", "1.1", 1, isTestCore = false)
    private val mgba = CoreStamp("mgba", "mGBA", "0.10.5", 1, isTestCore = false)

    /** Like a DS state: mostly zero pages, some tables, some noise. */
    private fun ndsLike(n: Int = 19_244_151): ByteArray {
        val b = ByteArray(n)
        var x = 12345
        for (i in 0 until n) {
            when ((i shr 16) % 8) {
                0 -> { x = x * 1103515245 + 12345; b[i] = (x ushr 16).toByte() }
                1 -> b[i] = (i and 0x3F).toByte()
                else -> {}
            }
        }
        return b
    }

    private fun file(state: ByteArray, p: Platform = Platform.NDS, core: CoreStamp = melon) =
        StateFile(newStateHeader("g", "G", p, core, slot = 1, now = 1L), state, byteArrayOf(9, 8, 7))

    @Test fun largeStateIsStoredDeflatedAndRestoredExactly() {
        val st = ndsLike()
        val enc = StateContainer.encode(file(st))
        assertTrue("stored deflated: ${enc.size} of ${st.size}", enc.size < st.size / 2)
        val d = StateContainer.decode(enc) as StateDecode.Ok
        assertArrayEquals(st, d.file.state)
        assertEquals(2, d.file.header.formatVersion)
        assertEquals(st.size, d.file.header.stateLength)
        assertArrayEquals(byteArrayOf(9, 8, 7), d.file.thumbnail)
    }

    @Test fun smallStateIsWrittenAsBefore() {
        val st = ByteArray(300_000) { (it * 7).toByte() }
        val enc = StateContainer.encode(file(st, Platform.GBA, mgba))
        assertTrue("raw: ${enc.size}", enc.size > st.size)
        val d = StateContainer.decode(enc) as StateDecode.Ok
        assertEquals("version 1 file, readable by older builds", 1, d.file.header.formatVersion)
        assertTrue(!String(enc, Charsets.ISO_8859_1).contains("stateCodec"))
        assertArrayEquals(st, d.file.state)
    }

    /** Re-signs a container after its body was changed, so only the inner checks can catch the change. */
    private fun resign(enc: ByteArray, change: (ByteArray) -> ByteArray): ByteArray {
        val body = change(enc.copyOf(enc.size - 32))
        return body + java.security.MessageDigest.getInstance("SHA-256").digest(body)
    }

    @Test fun damagedDeflatedDataIsRefused() {
        val st = ndsLike(2_000_000)
        val enc = StateContainer.encode(file(st))
        // outer checksum
        val flipped = enc.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        assertEquals(StateProblem.CHECKSUM, (StateContainer.decode(flipped) as StateDecode.Invalid).problem)
        // inner data changed under a valid outer checksum: inflate or the snapshot hash refuses it
        val inner = resign(enc) { b -> b.also { it[b.size / 2] = (it[b.size / 2].toInt() xor 0x55).toByte() } }
        assertEquals(StateProblem.CHECKSUM, (StateContainer.decode(inner) as StateDecode.Invalid).problem)
    }

    @Test fun inflateNeverReturnsAnotherLength() {
        val st = ndsLike(1_500_000)
        val packed = StateContainer.deflate(st)
        assertArrayEquals(st, StateContainer.inflate(packed, st.size))
        assertEquals(null, StateContainer.inflate(packed, st.size - 1))
        assertEquals(null, StateContainer.inflate(packed, st.size + 1))
        assertEquals(null, StateContainer.inflate(packed.copyOf(packed.size / 2), st.size))
        assertEquals(null, StateContainer.inflate(ByteArray(100) { 7 }, 1000))
    }

    @Test fun reservationFollowsTheStoredSize() {
        val st = ndsLike()
        val r = StateContainer.reserveSizeFor(st)
        assertTrue("reserve $r < raw ${st.size}", r < st.size)
        assertTrue(r >= StateContainer.deflate(st).size)
        val small = ByteArray(200_000)
        assertEquals(small.size, StateContainer.reserveSizeFor(small))
        // incompressible: never more than the raw size
        val noise = java.util.Random(1).let { rnd -> ByteArray(2_000_000).also { rnd.nextBytes(it) } }
        assertEquals(noise.size, StateContainer.reserveSizeFor(noise))
    }

    @Test fun slotStoreRoundTripsADeflatedState() {
        val root = java.nio.file.Files.createTempDirectory("gacompress").toFile()
        try {
            val s = GameDataStore(root, "g")
            val st = ndsLike()
            s.slots.save(3, newStateHeader("g", "G", Platform.NDS, melon, slot = 3), st, byteArrayOf(1))
            val onDisk = root.walkTopDown().filter { it.isFile && it.name.endsWith(StateContainer.EXTENSION) }.sumOf { it.length() }
            assertTrue("slot file $onDisk bytes for a ${st.size}-byte state", onDisk < st.size / 2)
            assertArrayEquals(st, (s.slots.load(3, melon) as SlotLoad.Ok).file.state)
        } finally { root.deleteRecursively() }
    }

    @Test fun rewindBufferKeepsLargeSnapshotsDeflated() {
        val b = RewindBuffer(64L * 1024 * 1024)
        val snaps = (0 until 12).map { k -> ndsLike(4_000_000).also { it[100] = k.toByte() } }
        snaps.forEachIndexed { k, st -> b.pushPacked(k * 2000L, StateContainer.deflate(st), st.size) }
        assertEquals("all 12 fit deflated (raw: 16 MB budget for 4 MB each)", 12, b.count)
        assertTrue(b.usedBytes < 12L * 4_000_000 / 2)
        val r = b.rewind(5000, now = 22_000) as RewindBuffer.Result.Ok
        assertArrayEquals(snaps[8], r.snapshot) // 22 s - 5 s = 17 s -> newest at or before: 16 s = #8
        assertEquals(6000L, r.wentBackMillis)
        assertEquals(9, b.count)
        // a snapshot taken before the rewind (older than the newest kept) never comes back as newer history
        b.pushPacked(15_000, StateContainer.deflate(snaps[7]), snaps[7].size)
        assertEquals(9, b.count)
    }

    @Test fun rewindBufferMixesRawAndPackedAndRefusesDamage() {
        val b = RewindBuffer(10L * 1024 * 1024)
        b.push(0, ByteArray(1000) { 1 })
        val st = ndsLike(2_000_000)
        val packed = StateContainer.deflate(st)
        b.pushPacked(1000, packed.copyOf(packed.size / 2), st.size) // damaged
        assertEquals(RewindBuffer.Result.NotEnoughHistory, b.rewind(0, now = 1000))
        assertEquals("damaged history is dropped", 0, b.count)
        b.push(2000, ByteArray(1000) { 2 })
        b.pushPacked(3000, packed, st.size)
        assertArrayEquals(ByteArray(1000) { 2 }, (b.rewind(1000, now = 3000) as RewindBuffer.Result.Ok).snapshot)
    }
}
