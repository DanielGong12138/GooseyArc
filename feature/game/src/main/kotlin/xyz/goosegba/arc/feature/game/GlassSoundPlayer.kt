// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import xyz.goosegba.arc.core.model.GlassBall
import xyz.goosegba.arc.core.model.GlassSound
import java.io.File
import java.util.concurrent.Executors

/**
 * X-MOTION-04: plays the synthesized glass clicks through the platform SoundPool (no new dependency). The sounds are
 * generated once into the app's cache (deterministic, see [GlassSound]) on a background thread and never touch the
 * game's audio path: recordings take only [GameAudio]'s PCM, so these feedback sounds are never in a game recording.
 * Nothing plays while muted, paused, in the background or before the sounds are loaded; [stopAll] silences ringing
 * clicks at once (pause, background, leaving the game).
 */
class GlassSoundPlayer(context: Context) {
    private val app = context.applicationContext
    private val pool = SoundPool.Builder().setMaxStreams(3)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private val ids = java.util.concurrent.ConcurrentHashMap<GlassSound.Tier, IntArray>()
    @Volatile private var loaded = 0
    private val gate = GlassSound.Gate()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "glass-sound").apply { isDaemon = true } }
    private var variant = 0
    @Volatile var enabled = true
    @Volatile var volume = 0.6f
    @Volatile var allowed = false
    @Volatile private var released = false
    // diagnostics (tests): sounds started / skipped
    @Volatile var played = 0; private set
    init { active = this }
    @Volatile var skipped = 0; private set
    private val streams = IntArray(3); private var nextStream = 0

    init {
        pool.setOnLoadCompleteListener { _, _, status -> if (status == 0) loaded++ }
        io.execute {
            runCatching {
                val dir = File(app.cacheDir, "glass").apply { mkdirs() }
                for (tier in GlassSound.Tier.entries) {
                    ids[tier] = IntArray(VARIANTS) { v ->
                        val f = File(dir, "${GEN}_${tier.name.lowercase()}_$v.wav")
                        if (!f.isFile || f.length() < 1000) f.writeBytes(GlassSound.wav(GlassSound.click(tier, v)))
                        if (released) return@execute
                        pool.load(f.path, 1)
                    }
                }
            }
        }
    }

    val ready: Boolean get() = loaded >= GlassSound.Tier.entries.size * VARIANTS

    /** Plays the strongest of [hits] if the gate lets it through. Never blocks (SoundPool queues the start). */
    fun onHits(hits: List<GlassBall.Hit>) {
        val h = hits.firstOrNull() ?: return
        if (!enabled || !allowed || volume <= 0f || !ready || released) { skipped++; return }
        val tier = gate.allow(h.speed, SystemClock.elapsedRealtimeNanos()) ?: return
        val id = ids[tier]?.get(variant) ?: return
        variant = (variant + 1) % VARIANTS
        val v = volume * GlassSound.volumeFor(h.speed)
        val (l, r) = GlassSound.pan(h.angle)
        val s = pool.play(id, v * l, v * r, 1, 0, 1f)
        if (s != 0) { synchronized(streams) { streams[nextStream] = s; nextStream = (nextStream + 1) % streams.size }; played++ }
    }

    /** Silences anything still ringing (pause, background, mute, leaving the game). */
    fun stopAll() { synchronized(streams) { for (i in streams.indices) { if (streams[i] != 0) pool.stop(streams[i]); streams[i] = 0 } }; gate.reset() }

    fun release() { if (active === this) active = null; released = true; stopAll(); io.shutdownNow(); pool.release() }

    companion object {
        /** The player of the glass view on screen (tests: how many clicks were handed to SoundPool). */
        @Volatile var active: GlassSoundPlayer? = null; private set
        const val VARIANTS = 4
        /** Bump when the synthesis changes so cached files are regenerated. */
        const val GEN = "g1"
    }
}
