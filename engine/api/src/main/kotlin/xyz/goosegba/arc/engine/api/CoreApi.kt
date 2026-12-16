// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.api

import xyz.goosegba.arc.core.model.Platform

/**
 * Kotlin view of the unified core interface. The native side is `engine/abi/include/ga_core.h`
 * (GA_CORE_ABI_VERSION 1). See ARCHITECTURE.md §4.
 */
enum class CoreCapability(val bit: Long) {
    SAVESTATE(1L shl 0),
    SAVE_RAM(1L shl 1),
    FORCE_FLUSH(1L shl 2),
    CHEATS(1L shl 3),
    MEMORY_READ(1L shl 4),
    MULTI_SCREEN(1L shl 5),
    TOUCH(1L shl 6),
    MICROPHONE(1L shl 7),
    LID(1L shl 8),
    /** D-126: the core passes the phone's motion ([InputState.motion]) to cartridges with a motion sensor. */
    MOTION(1L shl 9),
    ;

    companion object {
        fun fromMask(mask: Long): Set<CoreCapability> = entries.filter { mask and it.bit != 0L }.toSet()
    }
}

/** Button bit positions shared with ga_core.h (GA_BTN_*). */
object Buttons {
    const val A = 1 shl 0
    const val B = 1 shl 1
    const val SELECT = 1 shl 2
    const val START = 1 shl 3
    const val RIGHT = 1 shl 4
    const val LEFT = 1 shl 5
    const val UP = 1 shl 6
    const val DOWN = 1 shl 7
    const val R = 1 shl 8
    const val L = 1 shl 9
    const val X = 1 shl 10
    const val Y = 1 shl 11
}

data class CoreInfo(
    val id: String,
    val name: String,
    val version: String,
    val licenseSpdx: String,
    val capabilities: Set<CoreCapability>,
    val isTestCore: Boolean,
)

/**
 * [width] is one screen's width; [height] is the height of the frame the runtime delivers, i.e. all [screens] stacked
 * (NDS: 256 x 384, top over bottom; D-133: the bridge stacks per-screen callbacks by ga_video_frame.screen).
 */
data class AvInfo(val width: Int, val height: Int, val fps: Double, val sampleRate: Int, val screens: Int, val sensors: Int = 0) {
    /** D-126: the loaded game's cartridge has an accelerometer (GBA tilt cartridge, GB MBC7) / a gyroscope. */
    val hasAccel: Boolean get() = sensors and SENSOR_ACCEL != 0
    val hasGyro: Boolean get() = sensors and SENSOR_GYRO != 0
    companion object { const val SENSOR_ACCEL = 1; const val SENSOR_GYRO = 2 }
}

/**
 * D-126: the phone's motion for a cartridge motion sensor, in the game picture's screen frame (x right, y up, z out of
 * the screen). Acceleration as an accelerometer reads it in milli-g (lying face up: z = +1000); angular rate in
 * milli-degrees per second, right-handed (gyroZ > 0 = turning counter-clockwise as the player sees the screen).
 */
data class MotionInput(val accelX: Int, val accelY: Int, val accelZ: Int, val gyroX: Int, val gyroY: Int, val gyroZ: Int)

data class InputState(
    val buttons: Int = 0,
    val turbo: Int = 0,
    val touchX: Int = 0,
    val touchY: Int = 0,
    val touchDown: Boolean = false,
    val micBlow: Boolean = false,
    val lidClosed: Boolean = false,
    /** D-126: null = no fresh reading (the core then uses a resting value). */
    val motion: MotionInput? = null,
)

/** Stable format numbers carried by ga_core_api.cheat_set. */
object CheatFormat {
    const val GBA_RAW = 1
    const val GB_GAMESHARK = 2
    const val NDS_AR = 3
    const val GBA_CB = 4
    const val GBA_GS_V12 = 5
    const val GBA_GS_V12_RAW = 6
    const val GBA_AR_V3 = 7
    const val GBA_AR_V3_RAW = 8
    const val GBA_AUTO = 9
    const val GBA_V12 = 10
    const val GBA_V3 = 11
    const val FC_GAME_GENIE = 12
    const val FC_RAW = 13
}

object CoreResult {
    const val OK = 0
    const val UNSUPPORTED = -1
    const val INVALID = -2
    const val BAD_STATE = -3
    const val IO = -4
    const val NO_MEMORY = -5
    const val ABI_MISMATCH = -100
    const val LOAD_FAILED = -101
}

/**
 * A running core instance. Only one may exist at a time (FUNCTIONAL_SPEC §22.3, F-EMU-07);
 * enforcement lives in the runtime session manager.
 */
interface CoreSession : AutoCloseable {
    val info: CoreInfo
    fun loadGame(rom: ByteArray): Int
    fun micInput(samples: ShortArray, count: Int): Int = CoreResult.UNSUPPORTED
    fun takeRumble(): Boolean = false
    fun avInfo(): AvInfo
    fun runFrame(input: InputState): Int
    /** Copies the last frame as ARGB_8888 into [out]; returns pixel count copied. */
    fun readFrame(out: IntArray): Int
    fun frameWidth(): Int
    fun frameHeight(): Int
    fun saveState(): ByteArray?
    fun loadState(state: ByteArray): Int
    fun saveRam(): ByteArray?
    fun saveRamDirty(): Boolean
    fun audioFramesProduced(): Long
    /**
     * E5-C: keep the core's audio (interleaved stereo int16, ABI v1 `ga_audio_cb`) for [readAudio], at most
     * [capacityFrames] stereo frames; more is dropped and counted ([audioDropped]). Off by default: nothing is kept.
     * Not a core ABI change: only the bridge keeps what the core already hands over. Core thread only.
     */
    fun audioCapture(on: Boolean, capacityFrames: Int) {}
    /** Moves kept samples into [out] (an even count, interleaved L R); returns how many. */
    fun readAudio(out: ShortArray): Int = 0
    /** Drops every kept sample (reset, state load, rewind: no old sound after a jump). */
    fun clearAudio() {}
    fun audioDropped(): Long = 0
    /** Loads a stored in-game save into the core (after [loadGame]); [CoreResult.INVALID] when the size does not fit. */
    fun loadSaveRam(data: ByteArray): Int
    /** Call after the save RAM returned by [saveRam] has been written to disk. */
    fun markSaveRamClean()
    /** Forces pending save writes inside the core (F-NDS-08); [CoreResult.UNSUPPORTED] if the core has none. */
    fun flushSave(): Int
    /** Reads [length] bytes of a memory region ([MemoryRegion]); null when unsupported or out of range. */
    fun readMemory(region: Int, offset: Int, length: Int): ByteArray?
    /** Core option (before [loadGame] where the core requires it); [CoreResult.UNSUPPORTED] for unknown keys. */
    fun setOption(key: String, value: String): Int
    /**
     * D-124 M-5: sets cheat [index] (ga_core_api.cheat_set, ABI v1 unchanged) to [code] in [format] ([CheatFormat]);
     * [code] null removes it. [CoreResult.INVALID]: a line the core does not accept (nothing changed);
     * [CoreResult.UNSUPPORTED]: no cheats or not this format. Core thread only.
     */
    fun setCheat(index: Int, enabled: Boolean, code: String?, format: Int): Int = CoreResult.UNSUPPORTED
    /** Parse an NDS, GBA or FC set on the core thread without replacing or enabling any slot. */
    fun checkCheat(code: String, format: Int): Int =
        if (format in CheatFormat.NDS_AR..CheatFormat.FC_RAW) setCheat(0, false, code, format or 0x100)
        else CoreResult.UNSUPPORTED
    /** Removes every cheat (ga_core_api.cheat_clear). */
    fun clearCheats() {}
    /**
     * Restarts the loaded game from power-on through the core's own reset (ga_core_api.reset, ABI v1). The core keeps
     * the game loaded and is expected to keep its in-game save memory; the caller re-applies the stored SAV anyway.
     * [CoreResult.UNSUPPORTED] when the core has no reset. Core thread only, like every other call.
     */
    fun reset(): Int
    /**
     * Whether the core has a reset of its own (ga_core_api.reset is set). Asked before anything irreversible happens,
     * so a core without one refuses the reset with nothing changed. Core thread only.
     */
    fun supportsReset(): Boolean
}

/** Memory regions shared with ga_core.h (GA_MEM_*). */
object MemoryRegion {
    const val WORK_RAM = 1
    const val WORK_RAM_2 = 2
    const val SAVE_RAM = 3
}
