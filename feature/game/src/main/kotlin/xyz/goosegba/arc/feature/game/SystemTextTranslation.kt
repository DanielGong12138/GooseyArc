// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.annotation.TargetApi
import android.content.Context
import android.icu.util.ULocale
import android.os.Build
import android.os.CancellationSignal
import android.view.translation.TranslationCapability
import android.view.translation.TranslationContext
import android.view.translation.TranslationManager
import android.view.translation.TranslationRequest
import android.view.translation.TranslationRequestValue
import android.view.translation.TranslationResponse
import android.view.translation.TranslationResponseValue
import android.view.translation.TranslationSpec
import android.view.translation.Translator as DeviceTranslator
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Called only on explicit user request. Send edited text to a ready system model, never the image. */
internal suspend fun translateOnDevice(context: Context, text: String, src: String, dst: String): String? {
    if (Build.VERSION.SDK_INT < 31 || text.isBlank() || text.length > 4000 || src.equals(dst, true)) return null
    return withTimeoutOrNull(6_000L) {
        DeviceTranslation31.translate(context.applicationContext, text.lines(), src, dst)
    }
}

@TargetApi(31)
private object DeviceTranslation31 {
    private val worker = Dispatchers.IO.asExecutor()

    // Prefer exact locales. Accept regional variants only within the same script (notably Hans and Hant).
    private fun rank(expected: ULocale, offered: ULocale): Int = when {
        expected.language.isEmpty() || expected.language != offered.language -> 0
        expected == offered -> 2
        ULocale.addLikelySubtags(expected).script == ULocale.addLikelySubtags(offered).script -> 1
        else -> 0
    }

    private fun pair(manager: TranslationManager, src: String, dst: String): TranslationCapability? {
        val from = ULocale.forLanguageTag(src)
        val to = ULocale.forLanguageTag(dst)
        val format = TranslationSpec.DATA_FORMAT_TEXT
        return manager.getOnDeviceTranslationCapabilities(format, format)
            .asSequence()
            .filter { it.state == TranslationCapability.STATE_ON_DEVICE }
            .map { it to rank(from, it.sourceSpec.locale) * rank(to, it.targetSpec.locale) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }?.first
    }

    private fun rendered(lines: List<String>, response: TranslationResponse): String? {
        if (response.translationStatus != TranslationResponse.TRANSLATION_STATUS_SUCCESS) return null
        val values = response.translationResponseValues
        var index = 0
        val result = lines.map { line ->
            if (line.isBlank()) return@map line
            val value = values.get(index++) ?: return null
            if (value.statusCode != TranslationResponseValue.STATUS_SUCCESS) return null
            value.text?.toString()?.takeIf { it.isNotBlank() } ?: return null
        }
        return result.joinToString("\n")
    }

    suspend fun translate(context: Context, lines: List<String>, src: String, dst: String): String? =
        suspendCancellableCoroutine { continuation ->
            val finished = AtomicBoolean()
            val session = AtomicReference<DeviceTranslator?>()
            val signal = CancellationSignal()

            fun close() {
                session.getAndSet(null)?.let { runCatching { it.destroy() } }
            }

            fun finish(result: String?) {
                if (!finished.compareAndSet(false, true)) return
                worker.execute {
                    if (result == null) runCatching { signal.cancel() }
                    close()
                }
                if (continuation.isActive) continuation.resume(result)
            }

            fun onReady(translator: DeviceTranslator?) {
                if (translator == null) return finish(null)
                session.set(translator)
                if (finished.get()) return close() // Creation callback arrived after timeout or page exit.
                try {
                    val request = TranslationRequest.Builder()
                        .setFlags(TranslationRequest.FLAG_TRANSLATION_RESULT)
                        .setTranslationRequestValues(lines.filterNot { it.isBlank() }.map { TranslationRequestValue.forText(it) })
                        .build()
                    translator.translate(request, signal, worker) { response ->
                        if (!finished.get() && response.isFinalResponse) {
                            finish(runCatching { rendered(lines, response) }.getOrNull())
                        }
                    }
                } catch (_: RuntimeException) {
                    finish(null)
                }
            }

            continuation.invokeOnCancellation { finish(null) }
            // Capability discovery is a blocking Binder call. A slow provider must not delay the UI timeout.
            worker.execute {
                if (finished.get()) return@execute
                try {
                    val manager = context.getSystemService(TranslationManager::class.java)
                    val match = manager?.let { pair(it, src, dst) }
                    if (manager == null || match == null || finished.get()) {
                        finish(null)
                    } else {
                        val spec = TranslationContext.Builder(match.sourceSpec, match.targetSpec).build()
                        manager.createOnDeviceTranslator(spec, worker, ::onReady)
                    }
                } catch (_: RuntimeException) {
                    finish(null)
                }
            }
        }
}
