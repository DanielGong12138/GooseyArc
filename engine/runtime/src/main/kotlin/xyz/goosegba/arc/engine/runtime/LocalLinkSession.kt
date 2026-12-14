// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import java.io.Closeable

/**
 * One exclusive owner for two local machines. All methods must be called on
 * the same thread. There is no API to extract or close an individual peer.
 */
class LocalLinkSession(nds: Boolean) : Closeable {
    private val thread = Thread.currentThread()
    private val loaded = BooleanArray(2)
    private var started = false
    private var owner = run {
        System.loadLibrary(if (nds) "ga_melonds" else "ga_mgba")
        NativeBridge.nativeLinkOpen(nds).also { check(it != 0L) }
    }

    private fun handle(): Long {
        check(Thread.currentThread() === thread && owner != 0L)
        return owner
    }

    private fun peer(side: Int): Long {
        require(side in 0..1)
        return NativeBridge.nativeLinkPeer(handle(), side)
    }

    fun load(side: Int, fd: Int, length: Long, save: ByteArray?) {
        val machine = peer(side)
        check(!started && !loaded[side])
        require(NativeBridge.nativeLoadGameFd(machine, fd, length) == 0)
        if (save != null) check(NativeBridge.nativeLoadSaveRam(machine, save) == 0)
        NativeBridge.nativeAudioCapture(machine, true, 4096)
        loaded[side] = true
    }

    fun connect(enabled: Boolean) {
        check(loaded.all { it } && (enabled || started))
        check(NativeBridge.nativeLinkConnect(handle(), enabled))
        started = true
    }

    fun step(buttonsA: Int, buttonsB: Int, penA: Int = -1, penB: Int = -1) {
        check(started)
        check(NativeBridge.nativeLinkStep(handle(), buttonsA, buttonsB, penA, penB) == 0)
    }

    fun readFrame(side: Int, pixels: IntArray, size: IntArray): Int {
        require(size.size >= 2)
        return NativeBridge.nativeReadFrame(peer(side), pixels, size)
    }

    fun readAudio(side: Int, samples: ShortArray): Int = NativeBridge.nativeAudioRead(peer(side), samples)
    fun save(side: Int): ByteArray? = NativeBridge.nativeSaveRam(peer(side))
    fun dirty(side: Int): Boolean = NativeBridge.nativeSaveRamDirty(peer(side))
    fun markSaved(side: Int) = NativeBridge.nativeMarkSaveRamClean(peer(side))

    internal fun readRam(side: Int, offset: Int, length: Int): ByteArray? =
        NativeBridge.nativeMemoryRead(peer(side), 1, offset, length)

    override fun close() {
        if (owner != 0L) {
            NativeBridge.nativeLinkClose(handle())
            owner = 0L
        }
    }
}
