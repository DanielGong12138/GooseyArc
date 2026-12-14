// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.designsystem

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Short, bounded effects. No bypass flags, repeating waveforms or global vibration cancellation. */
class Feedback private constructor(private val motor: Vibrator) {
    companion object {
        fun of(context: Context): Feedback? = runCatching {
            val motor = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
                else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
            motor?.takeIf { it.hasVibrator() }?.let { Feedback(it) }
        }.getOrNull()
    }

    fun pulse(level: Int, cartridge: Boolean = false): Boolean {
        if (level <= 0) return false
        val n = level.coerceAtMost(10)
        return runCatching {
            val amplitude = if (motor.hasAmplitudeControl()) 95 + 16 * n else VibrationEffect.DEFAULT_AMPLITUDE
            val effect = VibrationEffect.createOneShot((if (cartridge) 32L else 16L) + n * 3L, amplitude)
            if (Build.VERSION.SDK_INT >= 33) {
                val usage = if (cartridge) VibrationAttributes.USAGE_MEDIA else VibrationAttributes.USAGE_TOUCH
                motor.vibrate(effect, VibrationAttributes.Builder().setUsage(usage).build())
            } else {
                val usage = if (cartridge) AudioAttributes.USAGE_GAME else AudioAttributes.USAGE_ASSISTANCE_SONIFICATION
                @Suppress("DEPRECATION")
                motor.vibrate(effect, AudioAttributes.Builder().setUsage(usage).build())
            }
            true
        }.getOrDefault(false)
    }
}
