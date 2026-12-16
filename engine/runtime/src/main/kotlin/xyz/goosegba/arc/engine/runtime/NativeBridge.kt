// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import java.nio.ByteBuffer
import java.util.function.Predicate

/** Raw JNI entry points into libga_runtime.so. Use [NativeCoreSession] instead of calling these directly. */
internal object NativeBridge {
    init {
        System.loadLibrary("ga_runtime")
    }

    external fun nativeLinkOpen(nds: Boolean): Long
    external fun nativeLinkPeer(owner: Long, side: Int): Long
    external fun nativeLinkConnect(owner: Long, connected: Boolean): Boolean
    external fun nativeLinkStep(owner: Long, first: Int, second: Int, penA: Int, penB: Int): Int
    external fun nativeLinkClose(owner: Long)
    external fun nativeOpen(libName: String, outError: IntArray): Long
    external fun nativeClose(handle: Long)
    external fun nativeInfo(handle: Long, outNums: LongArray): Array<String>
    external fun nativeLoadGame(handle: Long, rom: ByteArray): Int
    external fun nativeAbi(handle: Long): Int
    external fun nativeLoadGameFd(handle: Long, fd: Int, bytes: Long): Int
    external fun nativeLoadCheckedGameFd(handle: Long, fd: Int, bytes: Long, accept: Predicate<ByteBuffer>): Int
    external fun nativeMicInput(handle: Long, samples: ShortArray, count: Int): Int
    external fun nativeTakeRumble(handle: Long): Boolean
    external fun nativeAvInfo(handle: Long, out: IntArray)
    external fun nativeRunFrame(
        handle: Long, buttons: Int, turbo: Int, touchX: Int, touchY: Int,
        touchDown: Boolean, mic: Boolean, lid: Boolean,
        ax: Int, ay: Int, az: Int, motionValid: Boolean, gx: Int, gy: Int, gz: Int, // D-126
    ): Int
    external fun nativeReadFrame(handle: Long, out: IntArray, outSize: IntArray): Int
    external fun nativeSaveState(handle: Long): ByteArray?
    external fun nativeLoadState(handle: Long, state: ByteArray): Int
    external fun nativeSaveRam(handle: Long): ByteArray?
    external fun nativeSaveRamDirty(handle: Long): Boolean
    external fun nativeAudioFrames(handle: Long): Long
    external fun nativeAudioCapture(handle: Long, on: Boolean, capFrames: Int)
    external fun nativeAudioRead(handle: Long, out: ShortArray): Int
    external fun nativeAudioClear(handle: Long)
    external fun nativeAudioDropped(handle: Long): Long
    external fun nativeLoadSaveRam(handle: Long, data: ByteArray): Int
    external fun nativeMarkSaveRamClean(handle: Long)
    external fun nativeFlushSave(handle: Long): Int
    external fun nativeMemoryRead(handle: Long, region: Int, offset: Int, length: Int): ByteArray?
    external fun nativeSetOption(handle: Long, key: String, value: String): Int
    external fun nativeCheatSet(handle: Long, index: Int, enabled: Boolean, code: String?, format: Int): Int
    external fun nativeCheatClear(handle: Long)
    /** ga_core_api.reset (ABI v1, unchanged); [CoreResult.UNSUPPORTED] when the core leaves it empty. */
    external fun nativeReset(handle: Long): Int
    /** True when the core sets ga_core_api.reset (nothing is called; ABI unchanged). */
    external fun nativeCanReset(handle: Long): Boolean
}
