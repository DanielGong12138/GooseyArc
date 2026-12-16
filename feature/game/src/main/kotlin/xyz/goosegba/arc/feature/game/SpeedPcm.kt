// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Stereo PCM for non-integral rates. The regular 1× and integral fast-forward paths stay unchanged.
 * Keep only the unplayed fraction of the current batch here, outside the latency-limited output ring. */
internal class SpeedPcm {
    enum class Mode { MUTE, RESAMPLE, KEEP_PITCH }
    private var mode = Mode.MUTE
    private var speed = 0
    private var phase = 0
    private var previousLeft = 0
    private var previousRight = 0
    private var sumLeft = 0
    private var sumRight = 0
    private var primed = false
    private var pending = 0
    private var served = 0
    private val pitch = PitchPreservingAudio()
    private var grain = ShortArray(0)
    private var fromLeft = 0
    private var fromRight = 0
    private var fade = 0

    var pcm = ShortArray(0)
        private set

    fun reset() {
        clearBatch()
        fromLeft = 0
        fromRight = 0
        fade = 0
    }

    private fun clearBatch() {
        speed = 0
        phase = 0
        pending = 0
        served = 0
        primed = false
        sumLeft = 0
        sumRight = 0
        pitch.reset()
    }

    /** Call for every nominal tick, including a hold with zero new samples. Returns interleaved shorts. */
    fun tick(input: ShortArray, samples: Int, rate: Int, credit: Int, action: Mode): Int {
        if (speed != rate || mode != action) {
            // Muting must also silence the rest of a partially played slow frame.
            clearBatch()
            speed = rate
            mode = action
            fade = FADE
        }
        if (served > 0 && pending > 0) pcm.copyInto(pcm, 0, served * 2, (served + pending) * 2)
        val frames = samples / 2
        val total = frames * 100 + phase
        val count = total / rate
        val required = (pending + count) * 2
        if (pcm.size < required) pcm = pcm.copyOf(maxOf(required, pcm.size * 2))
        when {
            action == Mode.MUTE -> java.util.Arrays.fill(pcm, pending * 2, required, 0)
            action == Mode.KEEP_PITCH && rate > 100 && count > 0 -> {
                grain = pitch.grain(input, samples, count, grain).first
                grain.copyInto(pcm, pending * 2, 0, count * 2)
            }
            rate < 100 -> interpolate(input, frames, rate)
            else -> average(input, frames, rate)
        }
        phase = total % rate
        pending += count
        // The last tick before the next whole-frame boundary consumes the exact remainder.
        served = ((pending.toLong() * rate + (rate + credit) / 2) / (rate + credit)).toInt()
        pending -= served
        soften(pcm, served)
        return served * 2
    }

    /** One resampling phase for both channels, carried across frame boundaries. */
    private fun interpolate(input: ShortArray, frames: Int, rate: Int) {
        if (!primed && frames > 0) {
            previousLeft = input[0].toInt()
            previousRight = input[1].toInt()
            primed = true
        }
        var out = pending * 2
        var t = rate - phase
        for (i in 0 until frames) {
            val left = input[2 * i].toInt()
            val right = input[2 * i + 1].toInt()
            while (t <= 100) {
                pcm[out++] = (previousLeft + (left - previousLeft) * t / 100).toShort()
                pcm[out++] = (previousRight + (right - previousRight) * t / 100).toShort()
                t += rate
            }
            t -= 100
            previousLeft = left
            previousRight = right
        }
    }

    private fun average(input: ShortArray, frames: Int, rate: Int) {
        var used = phase
        var out = pending * 2
        for (i in 0 until frames) {
            var weight = 100
            while (weight > 0) {
                val n = minOf(weight, rate - used)
                sumLeft += input[2 * i] * n
                sumRight += input[2 * i + 1] * n
                used += n
                weight -= n
                if (used == rate) {
                    pcm[out++] = (sumLeft / rate).toShort()
                    pcm[out++] = (sumRight / rate).toShort()
                    used = 0
                    sumLeft = 0
                    sumRight = 0
                }
            }
        }
    }

    /** Smooth only a transition. Uninterrupted normal playback never touches the samples. */
    fun normal(input: ShortArray, samples: Int) {
        if (speed != 0) {
            clearBatch()
            fade = FADE
        }
        if (fade > 0) soften(input, samples / 2) else rememberEnd(input, samples / 2)
    }

    private fun rememberEnd(buffer: ShortArray, frames: Int) {
        if (frames > 0) {
            fromLeft = buffer[2 * frames - 2].toInt()
            fromRight = buffer[2 * frames - 1].toInt()
        }
    }

    private fun soften(buffer: ShortArray, frames: Int) {
        for (i in 0 until minOf(frames, fade)) {
            val m = FADE - fade
            buffer[2 * i] = ((fromLeft * fade + buffer[2 * i] * m) / FADE).toShort()
            buffer[2 * i + 1] = ((fromRight * fade + buffer[2 * i + 1] * m) / FADE).toShort()
            fade--
        }
        rememberEnd(buffer, frames)
    }

    private companion object { const val FADE = 64 }
}
