// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** One stereo grain per emulation batch. Match both channels with one time offset
 * and overlap the seam without playing samples at a higher sampling rate. */
internal class PitchPreservingAudio {
    private var tail = ShortArray(0)
    private var valid = 0
    fun reset() { valid = 0 }

    fun process(pcm: ShortArray, samples: Int, speed: Int, reuse: ShortArray): Pair<ShortArray, Int> =
        grain(pcm, samples, samples / 2 / speed, reuse)

    fun grain(pcm: ShortArray, samples: Int, keep: Int, reuse: ShortArray): Pair<ShortArray, Int> {
        val frames = samples / 2
        if (keep == 0) return reuse to 0
        val out = if (reuse.size >= keep * 2) reuse else ShortArray(keep * 2)
        val fade = minOf(keep / 4, 192, frames - keep)
        val end = frames - keep - fade
        var start = end
        if (valid == fade && fade > 0) {
            var best = Long.MAX_VALUE
            for (offset in end downTo maxOf(0, end - keep / 2)) {
                var score = 0L
                for (i in 0 until fade * 2 step 8) {
                    val j = offset * 2 + i
                    val l = pcm[j] - tail[i]
                    val r = pcm[j + 1] - tail[i + 1]
                    score += l.toLong() * l + r.toLong() * r
                    if (score >= best) break
                }
                if (score < best) { start = offset; best = score }
                if (best == 0L) break
            }
        }
        pcm.copyInto(out, 0, start * 2, (start + keep) * 2)
        if (valid == fade) for (i in 0 until fade * 2) {
            val w = i / 2 + 1
            out[i] = ((tail[i] * (fade - w) + out[i] * w) / fade).toShort()
        }
        if (tail.size < fade * 2) tail = ShortArray(fade * 2)
        pcm.copyInto(tail, 0, (start + keep) * 2, (start + keep + fade) * 2)
        valid = fade
        return out to keep * 2
    }
}
