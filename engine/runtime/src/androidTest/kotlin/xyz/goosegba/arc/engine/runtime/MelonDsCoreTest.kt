// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.Buttons
import xyz.goosegba.arc.engine.api.CoreCapability
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState
import xyz.goosegba.arc.engine.api.MemoryRegion
import java.io.File

/**
 * D-133: the REAL melonDS 1.1 core (Nintendo DS mode, interpreter, S2-patched) through Kotlin -> JNI -> dlopen
 * (libga_melonds.so) -> the formal ga_core ABI. Runs the self-made test program of tools/make_nds_test_rom.py (no game,
 * no BIOS, no firmware file, no logo data). The program publishes its own view of the inputs at main RAM 0x02200100
 * ({magic "GAT9", frame, keys, save counter, save ok, block x, block y, pen, touch x, touch y, ARM7 loops}), read here
 * with memory_read, so input, touch and save are checked both in the picture and inside the emulated machine.
 * Internal development only (D-133).
 */
@RunWith(AndroidJUnit4::class)
class MelonDsCoreTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().context
    private fun asset(name: String) = ctx.assets.open(name).use { it.readBytes() }
    private val rom by lazy { asset("ga-test-nds.nds") }

    private fun open(): NativeCoreSession = NativeCoreSession.open(CoreRegistry.MELONDS).also { assertEquals(CoreResult.OK, it.loadGame(rom)) }

    private fun run(s: NativeCoreSession, n: Int, input: InputState = InputState()) = repeat(n) { assertEquals(CoreResult.OK, s.runFrame(input)) }

    @Test fun ndsArMainRamAndKeyTrigger() {
        open().use { s ->
            val fmt = xyz.goosegba.arc.engine.api.CheatFormat.NDS_AR
            fun bytes() = s.readMemory(MemoryRegion.WORK_RAM, 0x202000, 4)!!
            run(s, 3)
            assertEquals(CoreResult.OK, s.setCheat(0, true, "02202000 12345678", fmt))
            assertEquals(CoreResult.OK, s.checkCheat("02202000 87654321", fmt))
            assertEquals(CoreResult.INVALID, s.checkCheat("04000130 00000000", fmt))
            assertEquals(CoreResult.INVALID, s.setCheat(0, true, "04000130 00000000", fmt))
            run(s, 1)
            assertArrayEquals(byteArrayOf(0x78,0x56,0x34,0x12), bytes())
            val keys = "94000130 FFFE0000\n12202000 00000075\n22202002 00000055\nD2000000 00000000"
            assertEquals(CoreResult.OK, s.setCheat(0, true, keys, fmt))
            run(s, 1)
            assertArrayEquals(byteArrayOf(0x78,0x56,0x34,0x12), bytes())
            run(s, 1, InputState(buttons = Buttons.A))
            assertArrayEquals(byteArrayOf(0x75,0,0x55,0x12), bytes())
            assertEquals(CoreResult.OK, s.setCheat(0, false, "02202000 00000000", fmt))
            run(s, 1)
            assertArrayEquals(byteArrayOf(0x75,0,0x55,0x12), bytes())
            s.clearCheats()
        }
    }

    private fun frame(s: NativeCoreSession): IntArray {
        val px = IntArray(256 * 384)
        assertEquals(px.size, s.readFrame(px))
        assertEquals(256, s.frameWidth()); assertEquals(384, s.frameHeight())
        return px
    }

    private fun hash(px: IntArray, from: Int = 0, to: Int = px.size): Long {
        var h = -0x340d631b7bdddcdbL
        for (i in from until to) { h = h xor (px[i].toLong() and 0xFFFFFFFFL); h *= 0x100000001b3L }
        return h
    }
    private fun top(px: IntArray) = hash(px, 0, 256 * 192)
    private fun bottom(px: IntArray) = hash(px, 256 * 192, 256 * 384)

    /** The test program's published words (see class comment). */
    private fun out(s: NativeCoreSession): IntArray {
        val b = s.readMemory(MemoryRegion.WORK_RAM, 0x200100, 44)
        assertNotNull("memory_read of main RAM", b)
        val bb = java.nio.ByteBuffer.wrap(b!!).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        return IntArray(11) { bb.getInt(it * 4) }.also { assertEquals("program running (GAT9)", 0x39544147, it[0]) }
    }

    @Test fun infoCapabilitiesAndAvInfo() {
        open().use { s ->
            assertEquals("melonds", s.info.id)
            assertEquals("GPL-3.0-or-later", s.info.licenseSpdx)
            assertFalse(s.info.isTestCore)
            // declared = implemented and tested here (G-IF-6); not declared: memory search, motion
            assertEquals(setOf(CoreCapability.SAVESTATE, CoreCapability.SAVE_RAM, CoreCapability.FORCE_FLUSH, CoreCapability.MULTI_SCREEN, CoreCapability.TOUCH,
                CoreCapability.MICROPHONE, CoreCapability.LID, CoreCapability.CHEATS), s.info.capabilities)
            val av = s.avInfo()
            assertEquals(256, av.width); assertEquals(384, av.height); assertEquals(2, av.screens)
            val want = 33_513_982.0 / 560_190.0
            assertTrue("fps ${av.fps} vs $want", kotlin.math.abs((av.fps - want) / want * 1e6) < 0.1)
            assertEquals(48_000, av.sampleRate)
            assertEquals(0, av.sensors)
            assertTrue(s.supportsReset())
            assertEquals(CoreResult.UNSUPPORTED, s.setCheat(0, true, "00000000 00000000", 1))
            assertEquals(CoreResult.UNSUPPORTED, s.setOption("melonds.unknown", "1"))
            Log.i("GA-melonds", "info ${s.info} av $av")
        }
    }

    @Test fun microphoneViaSpiAndLidWakeAfterStateLoad() {
        NativeCoreSession.open(CoreRegistry.MELONDS).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(asset("ga-test-nds-sensors.nds")))
            fun sensor(index: Int): Int {
                val data = s.readMemory(MemoryRegion.WORK_RAM, 0x200200 + 4 * index, 4)!!
                return java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            }
            run(s, 20)
            assertEquals(2048, sensor(0))
            val original = sensor(1)
            run(s, 8, InputState(micBlow = true))
            assertTrue(sensor(1) > original)
            run(s, 8)
            assertEquals(2048, sensor(0))
            val samples = ShortArray(1024) { 8192 }
            assertEquals(CoreResult.INVALID, s.micInput(samples, samples.size + 1))
            repeat(12) {
                assertEquals(CoreResult.OK, s.micInput(samples, samples.size))
                run(s, 1)
            }
            assertEquals(2560, sensor(0))
            assertEquals(CoreResult.OK, s.micInput(samples, 0))
            run(s, 8)
            assertEquals(2048, sensor(0))
            repeat(3) { cycle ->
                run(s, 4, InputState(lidClosed = true))
                val frame = out(s)[1]
                run(s, 4, InputState(lidClosed = true))
                assertEquals(frame, out(s)[1])
                assertEquals(cycle + 1, sensor(2))
                assertEquals(cycle, sensor(3))
                val closed = s.saveState()!!
                run(s, 8)
                assertTrue(out(s)[1] > frame)
                assertEquals(cycle + 1, sensor(3))
                assertTrue((sensor(4) and (1 shl 22)) != 0)
                assertEquals(CoreResult.OK, s.loadState(closed))
                run(s, 8)
                assertTrue(out(s)[1] > frame)
                assertEquals(cycle + 1, sensor(3))
            }
        }
    }

    @Test fun bothScreensAreDeliveredAndFramesAreDeterministic() {
        val hashes = (0 until 2).map {
            open().use { s ->
                run(s, 120)
                val px = frame(s)
                val o = out(s)
                assertTrue("ARM9 ran its loop (frame ${o[1]})", o[1] in 100..121)
                assertTrue("ARM7 ran (${o[10]})", o[10] > 0)
                assertNotEquals("top and bottom screens differ", top(px), bottom(px))
                // bottom = backdrop: no touch -> rgb(0, 10, 0) everywhere; top = gradient (many colours)
                assertEquals("bottom screen one colour", 1, px.copyOfRange(256 * 192, 256 * 384).toSet().size)
                assertTrue("top screen gradient", px.copyOfRange(0, 256 * 192).toSet().size > 100)
                top(px) to bottom(px)
            }
        }
        Log.i("GA-melonds", "frame hashes after 120 frames: top=%016x bottom=%016x".format(hashes[0].first, hashes[0].second))
        assertEquals("same program, same frames, same pictures", hashes[0], hashes[1])
    }

    @Test fun fastBatchKeepsGuestInputAudioAndBothFinalScreens() {
        fun capture(batch: Boolean) = open().use { s ->
            run(s, 40)
            val idle = frame(s)
            val audio = s.audioFramesProduced()
            val input = InputState(buttons = Buttons.RIGHT, touchX = 200, touchY = 100, touchDown = true)
            if (batch) assertEquals(CoreResult.OK, s.setOption("nds.videoBatch", "8"))
            run(s, 7, input)
            if (batch) assertArrayEquals(idle, frame(s))
            run(s, 1, input)
            val shown = frame(s)
            assertNotEquals(bottom(idle), bottom(shown))
            val state = out(s)
            run(s, 3)
            assertEquals(bottom(idle), bottom(frame(s)))
            Triple(shown, state, s.audioFramesProduced() - audio)
        }
        val normal = capture(false)
        val batched = capture(true)
        assertArrayEquals(normal.first, batched.first)
        assertArrayEquals(normal.second, batched.second)
        assertEquals(normal.third, batched.third)
    }

    @Test fun everyButtonChangesThePictureAndReachesTheProgram() {
        open().use { s ->
            run(s, 100)
            val base = s.saveState()!!
            fun press(b: Int): Pair<Long, IntArray> {
                assertEquals(CoreResult.OK, s.loadState(base))
                run(s, 4, InputState(buttons = b))
                run(s, 1, InputState(buttons = b))
                return top(frame(s)) to out(s)
            }
            val (none, o0) = press(0)
            assertEquals(0, o0[2])
            val keys = mapOf(Buttons.A to 0x1, Buttons.B to 0x2, Buttons.SELECT to 0x4, Buttons.START to 0x8, Buttons.RIGHT to 0x10,
                Buttons.LEFT to 0x20, Buttons.UP to 0x40, Buttons.DOWN to 0x80, Buttons.R to 0x100, Buttons.L to 0x200,
                Buttons.X to 0x400, Buttons.Y to 0x800)
            val seen = HashSet<Long>().apply { add(none) }
            for ((b, bit) in keys) {
                val (h, o) = press(b)
                assertEquals("program sees key %x".format(bit), bit, o[2])
                assertNotEquals("picture changes with key %x".format(bit), none, h)
                seen += h
            }
            assertEquals("every key gives its own picture", keys.size + 1, seen.size)
            // the D-pad moves the block: 5 frames of RIGHT = +4..5 pixels
            val (_, r) = press(Buttons.RIGHT)
            assertTrue("block moved right (${r[5]})", r[5] in 123..125)
            val (_, d) = press(Buttons.DOWN)
            assertTrue("block moved down (${d[6]})", d[6] in 91..93)
        }
    }

    @Test fun touchReachesTheLowerScreenAndFollowsTheStylus() {
        open().use { s ->
            run(s, 100)
            val idle = bottom(frame(s))
            run(s, 3, InputState(touchX = 200, touchY = 100, touchDown = true))
            val o1 = out(s); val b1 = bottom(frame(s))
            assertEquals("pen down", 1, o1[7])
            assertEquals("touch x (ADC = x << 4)", 200 shl 4, o1[8])
            assertEquals("touch y (ADC = y << 4)", 100 shl 4, o1[9])
            assertNotEquals("bottom screen follows the touch", idle, b1)
            run(s, 3, InputState(touchX = 40, touchY = 170, touchDown = true))
            val o2 = out(s); val b2 = bottom(frame(s))
            assertEquals(40 shl 4, o2[8]); assertEquals(170 shl 4, o2[9])
            assertNotEquals("moved stylus, other colour", b1, b2)
            // out-of-range coordinates are clamped to the screen
            run(s, 3, InputState(touchX = 900, touchY = -5, touchDown = true))
            val o3 = out(s)
            assertEquals(255 shl 4, o3[8]); assertEquals(0, o3[9])
            run(s, 3, InputState())
            assertEquals("pen up", 0, out(s)[7])
            assertEquals("released: idle colour again", idle, bottom(frame(s)))
        }
    }

    @Test fun audioFramesAreDeliveredAndTheToneIsAudible() {
        open().use { s ->
            s.audioCapture(true, 48_000)
            val before = s.audioFramesProduced()
            run(s, 60)
            val produced = s.audioFramesProduced() - before
            assertTrue("about 802 stereo frames per video frame at 48 kHz ($produced / 60)", produced in 45_000L..50_000L)
            val buf = ShortArray(8192); var peak = 0; var total = 0
            while (true) { val n = s.readAudio(buf); if (n <= 0) break; total += n; for (k in 0 until n) peak = maxOf(peak, kotlin.math.abs(buf[k].toInt())) }
            Log.i("GA-melonds", "audio frames=$produced samples=$total peak=$peak")
            assertTrue("PSG tone audible (peak $peak)", peak > 2000)
            s.audioCapture(false, 0)
        }
    }

    @Test fun saveStateRoundTripRestoresTheSameFrames() {
        open().use { s ->
            run(s, 90, InputState(buttons = Buttons.RIGHT))
            val st = s.saveState()
            assertNotNull(st)
            Log.i("GA-melonds", "state size ${st!!.size}")
            run(s, 20, InputState(buttons = Buttons.DOWN))
            val after = frame(s).let { top(it) to bottom(it) }
            val o = out(s)
            assertEquals(CoreResult.OK, s.loadState(st))
            run(s, 20, InputState(buttons = Buttons.DOWN))
            assertEquals("same frames after load", after, frame(s).let { top(it) to bottom(it) })
            assertArrayEquals("same machine state", o, out(s))
            // a broken state is refused and the game keeps running unchanged: wrong console config word (offset 32,
            // first word of the NDSG section) and wrong magic
            val bad = st.copyOf().also { for (i in 32 until 36) it[i] = (it[i].toInt() xor 0xFF).toByte() }
            val badMagic = st.copyOf().also { it[0] = 'X'.code.toByte() }
            val keep = out(s)
            assertEquals(CoreResult.INVALID, s.loadState(bad))
            assertArrayEquals(keep, out(s))
            assertEquals(CoreResult.INVALID, s.loadState(badMagic))
            assertArrayEquals(keep, out(s))
            assertEquals(CoreResult.INVALID, s.loadState(st.copyOf(st.size / 2)))
            assertEquals(CoreResult.INVALID, s.loadState(ByteArray(8)))
            run(s, 2)
            assertEquals(keep[1] + 2, out(s)[1])
        }
    }

    @Test fun unsupportedCartFdDoesNotReplaceTheCurrentDsPictureOrSave() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File.createTempFile("ga-dsi-", ".nds", cache)
        try {
            file.writeBytes(asset("ga-test-nds-dsionly.nds"))
            open().use { s ->
                run(s, 60)
                run(s, 2, InputState(buttons = Buttons.START))
                run(s, 3)
                val previous = frame(s)
                val state = out(s)
                val sav = s.saveRam()!!
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                    assertEquals(CoreResult.UNSUPPORTED, s.loadGameFd(it.fd, file.length()))
                }
                assertArrayEquals(previous, frame(s))
                assertArrayEquals(state, out(s))
                assertArrayEquals(sav, s.saveRam())
                run(s, 2)
                assertEquals(state[1] + 2, out(s)[1])
            }
        } finally {
            file.delete()
        }
    }

    @Test fun resetRestartsTheGameAndKeepsTheCartridgeSave() {
        open().use { s ->
            run(s, 60)
            run(s, 2, InputState(buttons = Buttons.START)); run(s, 3)
            assertEquals(1, out(s)[3])
            assertEquals(CoreResult.OK, s.reset())
            run(s, 30)
            val o = out(s)
            assertTrue("restarted (frame ${o[1]})", o[1] < 30)
            assertEquals("save read back at boot", 1, o[3])
        }
    }

    @Test fun dsiOnlyCartridgeIsRefusedAndBadInputIsRejected() {
        NativeCoreSession.open(CoreRegistry.MELONDS).use { s ->
            assertEquals("not loaded yet", CoreResult.BAD_STATE, s.runFrame(InputState()))
            assertNull(s.saveState())
            assertEquals(CoreResult.UNSUPPORTED, s.loadGame(asset("ga-test-nds-dsionly.nds")))
            assertEquals(CoreResult.INVALID, s.loadGame(ByteArray(100)))
            assertEquals(CoreResult.BAD_STATE, s.runFrame(InputState()))
            // the DS cartridge still loads in the same session afterwards
            assertEquals(CoreResult.OK, s.loadGame(rom))
            run(s, 30)
            out(s)
        }
    }

    private fun count(dir: String) = File(dir).list()?.size ?: -1
    private fun mapsLines() = File("/proc/self/maps").readLines().size

    @Test fun openRunCloseManyTimesDoesNotGrow() {
        // warm-up: first load maps the library, the JIT-less core allocates its fixed memory
        repeat(2) { open().use { s -> run(s, 10) } }
        System.gc()
        val fd0 = count("/proc/self/fd"); val th0 = count("/proc/self/task"); val maps0 = mapsLines()
        val rss0 = File("/proc/self/statm").readText().split(" ")[1].toLong()
        repeat(25) { open().use { s -> run(s, 10); assertNotNull(s.saveState()) } }
        System.gc()
        val fd1 = count("/proc/self/fd"); val th1 = count("/proc/self/task"); val maps1 = mapsLines()
        val rss1 = File("/proc/self/statm").readText().split(" ")[1].toLong()
        Log.i("GA-melonds", "lifecycle x25: fd $fd0->$fd1 threads $th0->$th1 maps $maps0->$maps1 rssPages $rss0->$rss1")
        assertTrue("fds $fd0 -> $fd1", fd1 - fd0 <= 2)
        assertTrue("threads $th0 -> $th1", th1 - th0 <= 1)
        assertTrue("maps $maps0 -> $maps1", maps1 - maps0 <= 16)
        // 25 cores of ~40 MB each would be > 1 GB; allow 64 MB of allocator slack
        assertTrue("rss pages $rss0 -> $rss1", (rss1 - rss0) * 4096 < 64L * 1024 * 1024)
    }

    @Test fun mgbaAndMelonDsAlternateInOneProcess() {
        val gba = asset("ga-test-gba.gba")
        repeat(4) {
            NativeCoreSession.open(CoreRegistry.MGBA).use { g ->
                assertEquals("mgba", g.info.id)
                assertEquals(CoreResult.OK, g.loadGame(gba))
                repeat(10) { assertEquals(CoreResult.OK, g.runFrame(InputState(buttons = Buttons.A))) }
                assertEquals(240, g.avInfo().width); assertEquals(1, g.avInfo().screens)
            }
            open().use { s ->
                run(s, 30)
                assertEquals(2, s.avInfo().screens)
                out(s)
                frame(s)
            }
        }
    }
}
