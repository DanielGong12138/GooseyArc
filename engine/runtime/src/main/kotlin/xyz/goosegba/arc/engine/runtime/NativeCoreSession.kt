// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomDigest
import xyz.goosegba.arc.engine.api.AvInfo
import xyz.goosegba.arc.engine.api.CoreCapability
import xyz.goosegba.arc.engine.api.CoreDescriptor
import xyz.goosegba.arc.engine.api.CoreInfo
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.CoreSession
import xyz.goosegba.arc.engine.api.InputState

class CoreOpenException(val code: Int, message: String) : Exception(message)

/**
 * [CoreSession] backed by a native core library loaded through the JNI bridge.
 * Only one session can be open at a time; opening a second one fails with [CoreResult.BAD_STATE].
 */
class NativeCoreSession private constructor(private var handle: Long) : CoreSession {

    override val info: CoreInfo

    init {
        val nums = LongArray(2)
        val s = NativeBridge.nativeInfo(handle, nums)
        info = CoreInfo(s[0], s[1], s[2], s[3], CoreCapability.fromMask(nums[0]), nums[1] != 0L)
    }

    private fun h(): Long = handle.also { check(it != 0L) { "session closed" } }

    override fun loadGame(rom: ByteArray): Int = NativeBridge.nativeLoadGame(h(), rom)
    val negotiatedAbi: Int get() = NativeBridge.nativeAbi(h())
    /** Caller owns the descriptor and must keep it open until this synchronous call returns. */
    fun loadGameFd(fd: Int, bytes: Long): Int = NativeBridge.nativeLoadGameFd(h(), fd, bytes)

    /** Borrow the FD without seeking. Hash only the final native image, never its padding.
     * A rejected digest leaves the previous cartridge installed. */
    fun loadCheckedGameFd(fd: Int, bytes: Long, platform: Platform, accept: (RomDigest) -> Boolean): Int =
        NativeBridge.nativeLoadCheckedGameFd(h(), fd, bytes) { image ->
            image.remaining().toLong() == bytes && accept(RomDigest.read(image, platform))
        }

    override fun micInput(samples: ShortArray, count: Int): Int = NativeBridge.nativeMicInput(h(), samples, count)
    override fun takeRumble(): Boolean = NativeBridge.nativeTakeRumble(h())

    override fun avInfo(): AvInfo {
        val v = IntArray(6)
        NativeBridge.nativeAvInfo(h(), v)
        return AvInfo(v[0], v[1], v[3] / 1_000_000.0, v[4], v[2], sensors = v[5]) // fps in millionths (D-125); sensors D-126
    }

    override fun runFrame(input: InputState): Int {
        val m = input.motion
        return NativeBridge.nativeRunFrame(
            h(), input.buttons, input.turbo, input.touchX, input.touchY, input.touchDown, input.micBlow, input.lidClosed,
            m?.accelX ?: 0, m?.accelY ?: 0, m?.accelZ ?: 0, m != null, m?.gyroX ?: 0, m?.gyroY ?: 0, m?.gyroZ ?: 0,
        )
    }

    private val size = IntArray(2)

    override fun readFrame(out: IntArray): Int = NativeBridge.nativeReadFrame(h(), out, size)
    override fun frameWidth(): Int = size[0]
    override fun frameHeight(): Int = size[1]
    override fun saveState(): ByteArray? = NativeBridge.nativeSaveState(h())
    override fun loadState(state: ByteArray): Int = NativeBridge.nativeLoadState(h(), state)
    override fun saveRam(): ByteArray? = NativeBridge.nativeSaveRam(h())
    override fun saveRamDirty(): Boolean = NativeBridge.nativeSaveRamDirty(h())
    override fun audioFramesProduced(): Long = NativeBridge.nativeAudioFrames(h())
    override fun audioCapture(on: Boolean, capacityFrames: Int) = NativeBridge.nativeAudioCapture(h(), on, capacityFrames)
    override fun readAudio(out: ShortArray): Int = NativeBridge.nativeAudioRead(h(), out)
    override fun clearAudio() = NativeBridge.nativeAudioClear(h())
    override fun audioDropped(): Long = NativeBridge.nativeAudioDropped(h())
    override fun loadSaveRam(data: ByteArray): Int = NativeBridge.nativeLoadSaveRam(h(), data)
    override fun markSaveRamClean() = NativeBridge.nativeMarkSaveRamClean(h())
    override fun flushSave(): Int = NativeBridge.nativeFlushSave(h())
    override fun readMemory(region: Int, offset: Int, length: Int): ByteArray? = NativeBridge.nativeMemoryRead(h(), region, offset, length)
    override fun setOption(key: String, value: String): Int = NativeBridge.nativeSetOption(h(), key, value)
    override fun setCheat(index: Int, enabled: Boolean, code: String?, format: Int): Int = NativeBridge.nativeCheatSet(h(), index, enabled, code, format)
    override fun clearCheats() = NativeBridge.nativeCheatClear(h())
    override fun reset(): Int = NativeBridge.nativeReset(h())
    override fun supportsReset(): Boolean = NativeBridge.nativeCanReset(h())

    override fun close() {
        if (handle != 0L) {
            NativeBridge.nativeClose(handle)
            handle = 0L
        }
    }

    companion object {
        fun open(core: CoreDescriptor): NativeCoreSession {
            // Make sure the core library is resolvable by name inside the app's linker namespace.
            System.loadLibrary(core.libraryName)
            val err = IntArray(1)
            val handle = NativeBridge.nativeOpen(core.libraryName, err)
            if (handle == 0L) {
                throw CoreOpenException(err[0], "Cannot open core '${core.id}' (code ${err[0]})")
            }
            return NativeCoreSession(handle)
        }

        /** Sanity constant re-exported for callers. */
        const val OK = CoreResult.OK
    }
}
