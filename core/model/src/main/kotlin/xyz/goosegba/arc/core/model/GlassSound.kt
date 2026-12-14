// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/*
 * X-MOTION-04: original glass-ball click, synthesized from scratch (no recorded or third-party sample).
 * Model: a very short filtered-noise transient (the contact) plus a few inharmonic exponentially decaying partials
 * (the glass ringing). Force picks the level, a slight pitch rise and a brighter / longer ring. Fully deterministic
 * (seeded), so the generated sounds and their parameters can be registered in the asset provenance file.
 */
object GlassSound {
    const val RATE = 44_100

    /** One ringing partial: frequency ratio to the base, relative amplitude, decay time (s). */
    data class Partial(val ratio: Double, val amp: Double, val decay: Double)

    /** Strength tiers (MOTION-4: light / normal / strong). */
    enum class Tier(val level: Double, val pitch: Double, val ring: Double) { LIGHT(0.28, 0.97, 0.7), NORMAL(0.55, 1.0, 1.0), STRONG(0.9, 1.04, 1.3) }

    /** Generation parameters (registered in ASSET_PROVENANCE): base frequency, partials, transient length. */
    const val BASE_HZ = 2150.0
    val PARTIALS = listOf(Partial(1.0, 1.0, 0.090), Partial(1.59, 0.62, 0.070), Partial(2.43, 0.40, 0.052), Partial(3.68, 0.24, 0.034), Partial(5.12, 0.12, 0.022))
    const val TRANSIENT_S = 0.0025
    const val LENGTH_S = 0.30
    const val PEAK = 0.80

    /**
     * Mono PCM 16-bit of one click. [variant] (0..3) detunes the partials by a few cents and changes the noise seed,
     * so repeated hits never sound identical. Peak is normalised to [PEAK] × tier level (no clipping).
     */
    fun click(tier: Tier, variant: Int): ShortArray {
        val n = (LENGTH_S * tier.ring * RATE).toInt()
        val out = DoubleArray(n)
        val rnd = java.util.Random(0x6005E + tier.ordinal * 31L + variant)
        val detune = 1.0 + (variant - 1.5) * 0.004
        for ((i, p) in PARTIALS.withIndex()) {
            val f = BASE_HZ * p.ratio * tier.pitch * detune * (1.0 + (i * 0.0013 * variant))
            if (f >= RATE / 2.0) continue
            val decay = p.decay * tier.ring
            val phase = rnd.nextDouble() * 2 * PI
            val amp = p.amp * (if (i >= 3) (0.6 + 0.4 * tier.level) else 1.0) // strong hits are brighter
            for (k in 0 until n) { val t = k.toDouble() / RATE; out[k] += amp * exp(-t / decay) * sin(2 * PI * f * t + phase) }
        }
        // contact transient: high-passed noise with a fast attack / decay
        val tn = (TRANSIENT_S * RATE).toInt().coerceAtLeast(8)
        var prev = 0.0
        for (k in 0 until minOf(tn * 4, n)) {
            val w = rnd.nextGaussian(); val hp = w - prev; prev = w
            out[k] += 0.9 * hp * exp(-k.toDouble() / tn)
        }
        // 1 ms fade-in (no click at the start), 20 ms fade-out at the end
        val fi = RATE / 1000; val fo = RATE / 50
        for (k in 0 until minOf(fi, n)) out[k] *= k.toDouble() / fi
        for (k in 0 until minOf(fo, n)) out[n - 1 - k] *= k.toDouble() / fo
        val peak = out.maxOf { abs(it) }.takeIf { it > 0 } ?: 1.0
        val g = PEAK * tier.level / peak
        return ShortArray(n) { (out[it] * g * 32767).toInt().coerceIn(-32767, 32767).toShort() }
    }

    /** Tier for a hit speed (container radii / s), or null below the audible threshold. */
    fun tierFor(speed: Float): Tier? = when {
        speed < 0.25f -> null
        speed < 0.9f -> Tier.LIGHT
        speed < 2.2f -> Tier.NORMAL
        else -> Tier.STRONG
    }

    /** Volume (0..1) inside a tier from the hit speed, and left / right gains from the hit angle (equal power). */
    fun volumeFor(speed: Float): Float = (0.35f + 0.65f * (speed / 3f)).coerceIn(0.2f, 1f)
    fun pan(angle: Float): Pair<Float, Float> {
        val x = kotlin.math.cos(angle) // -1 left … 1 right
        val p = (x * 0.6f + 1f) / 2f      // keep it subtle (never fully one side)
        return Pair(kotlin.math.sqrt(1f - p), kotlin.math.sqrt(p))
    }

    /**
     * Decides which hits play: a cooldown ([cooldownMs]) between sounds and a limit while sounds still ring, so
     * bounces never pile up; nothing at rest (no hits). Time is the caller's monotonic clock.
     */
    class Gate(private val cooldownMs: Long = 60) {
        private var lastNs = Long.MIN_VALUE / 2
        var played = 0; private set
        var dropped = 0; private set
        fun allow(speed: Float, ns: Long): Tier? {
            val t = tierFor(speed) ?: return null
            if (ns - lastNs < cooldownMs * 1_000_000) { dropped++; return null }
            lastNs = ns; played++; return t
        }
        fun reset() { lastNs = Long.MIN_VALUE / 2 }
    }

    /** RIFF / WAVE file bytes of mono 16-bit PCM (evidence files only; never committed). */
    fun wav(pcm: ShortArray, rate: Int = RATE): ByteArray {
        val data = pcm.size * 2
        val b = java.nio.ByteBuffer.allocate(44 + data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray()).put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(data)
        pcm.forEach { b.putShort(it) }
        return b.array()
    }
}
