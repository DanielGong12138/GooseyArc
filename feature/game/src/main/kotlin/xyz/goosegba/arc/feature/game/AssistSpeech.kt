// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/*
 * Phase 7 / E7 (X-TOOL-04, D-122): reading text aloud with the system's TextToSpeech. No permission is needed, no voice is
 * bundled and nothing is downloaded: only voices already on the device are used, and the "install voice data" intent is
 * never sent (a missing voice is only reported). Lifecycle, owned by the assist page:
 *   start()  — binds the system engine (page shown, or the activity started again);
 *   pause()  — stop() + shutdown(), the engine is released (activity stopped); start() binds again;
 *   close()  — stop() + shutdown() for good (page left). Nothing works afterwards.
 * Call everything on the main thread; engine callbacks are posted back to it.
 */
class SpeechController(context: Context) {
    enum class Engine { IDLE, STARTING, READY, NONE, CLOSED }
    enum class Voice { AVAILABLE, MISSING_DATA, NOT_SUPPORTED, UNKNOWN }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null

    var engine by mutableStateOf(Engine.IDLE)
        private set
    var speaking by mutableStateOf(false)
        private set

    fun start() {
        if (tts != null || engine == Engine.CLOSED) return
        engine = Engine.STARTING
        val holder = arrayOfNulls<TextToSpeech>(1)
        // onInit may run inside the constructor (no engine): posting it lets [holder] be filled first
        val t = TextToSpeech(app) { status -> main.post { if (holder[0] != null && tts === holder[0]) onInit(status) } }
        holder[0] = t
        tts = t
        open += 1
    }

    private fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) { engine = Engine.NONE; return }
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { main.post { if (tts === t) speaking = true } }
            override fun onDone(utteranceId: String?) { main.post { if (tts === t) speaking = false } }
            @Deprecated("Deprecated in the platform; still abstract, so it must be implemented")
            override fun onError(utteranceId: String?) { main.post { if (tts === t) speaking = false } }
            override fun onError(utteranceId: String?, errorCode: Int) { main.post { if (tts === t) speaking = false } }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { main.post { if (tts === t) speaking = false } }
        })
        engine = Engine.READY
    }

    /** Whether a voice for [tag] (BCP-47) is already on the device. Asks the engine only; never installs anything. */
    fun voice(tag: String): Voice {
        val t = tts ?: return Voice.UNKNOWN
        if (engine != Engine.READY) return Voice.UNKNOWN
        return when (runCatching { t.isLanguageAvailable(Locale.forLanguageTag(tag)) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)) {
            TextToSpeech.LANG_AVAILABLE, TextToSpeech.LANG_COUNTRY_AVAILABLE, TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE -> Voice.AVAILABLE
            TextToSpeech.LANG_MISSING_DATA -> Voice.MISSING_DATA
            else -> Voice.NOT_SUPPORTED
        }
    }

    /** Reads [text] in [tag] at [ratePct] / [pitchPct] (100 = normal). false = not started (no engine or no voice). */
    fun speak(text: String, tag: String, ratePct: Int, pitchPct: Int): Boolean {
        val t = tts ?: return false
        if (engine != Engine.READY || text.isBlank() || voice(tag) != Voice.AVAILABLE) return false
        if (t.setLanguage(Locale.forLanguageTag(tag)) < TextToSpeech.LANG_AVAILABLE) return false
        t.setSpeechRate(ratePct.coerceIn(10, 400) / 100f)
        t.setPitch(pitchPct.coerceIn(10, 400) / 100f)
        val max = TextToSpeech.getMaxSpeechInputLength()
        val ok = t.speak(if (text.length > max) text.substring(0, max) else text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE) == TextToSpeech.SUCCESS
        if (ok) speaking = true
        return ok
    }

    fun stop() {
        tts?.stop()
        speaking = false
    }

    /** Activity stopped: stop and release the engine; [start] binds it again. */
    fun pause() {
        release()
        if (engine != Engine.CLOSED) engine = Engine.IDLE
    }

    /** Page left or tool closed: stop and release for good. */
    fun close() {
        release()
        engine = Engine.CLOSED
    }

    private fun release() {
        val t = tts ?: return
        tts = null
        speaking = false
        runCatching { t.stop() }
        runCatching { t.shutdown() }
        open -= 1
    }

    companion object {
        private const val UTTERANCE = "ga-assist"

        /** Engines bound and not yet shut down (all controllers). Read by device tests to check the release. */
        @Volatile var open: Int = 0
            private set
    }
}
