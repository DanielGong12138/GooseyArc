// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.designsystem

import android.content.ComponentCallbacks2
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Picture memory in one place (X-GPQ-03 / 06, D-120).
 *
 * - Every cache of decoded pictures is bounded by **bytes** (width × height × 4), never by a count of pictures.
 * - [onTrim] is the single release point, called from `Application.onTrimMemory`: when the UI is hidden
 *   (`TRIM_MEMORY_UI_HIDDEN` and above) every cache is emptied; while running low the caches are halved.
 * - Emptying a cache only drops the cache's reference. A picture still drawn by a composable stays valid until
 *   nothing refers to it (no `recycle()`), so nothing in use is ever freed under another thread.
 * - Holders that are not caches (generated skin layers and similar) register a listener with [addTrimListener]
 *   and rebuild what they need when they are shown again.
 */
object ImageMemory {
    class Cache<K : Any> internal constructor(val name: String, val maxBytes: Int) {
        private val lru = object : LruCache<K, ImageBitmap>(maxBytes) {
            override fun sizeOf(key: K, value: ImageBitmap): Int = bytesOf(value)
        }
        operator fun get(key: K): ImageBitmap? = lru.get(key)
        /** A picture larger than the whole budget is not kept (it is still returned to the caller by the loader). */
        fun put(key: K, value: ImageBitmap) { if (bytesOf(value) <= maxBytes) lru.put(key, value) }
        fun remove(key: K) { lru.remove(key) }
        fun clear() = lru.evictAll()
        fun trimTo(fraction: Float) = lru.trimToSize((maxBytes * fraction).toInt())
        val bytes: Int get() = lru.size()
        val count: Int get() = lru.snapshot().size
    }

    private val caches = CopyOnWriteArrayList<Cache<*>>()
    private val listeners = CopyOnWriteArrayList<(Int) -> Unit>()

    /** Creates and registers a byte-bounded picture cache. */
    fun <K : Any> cache(name: String, maxBytes: Int): Cache<K> = Cache<K>(name, maxBytes).also { caches += it }

    fun addTrimListener(l: (Int) -> Unit) { listeners += l }
    fun removeTrimListener(l: (Int) -> Unit) { listeners -= l }

    /** Bytes held by all registered caches (for tests and the memory report). */
    val cachedBytes: Long get() = caches.sumOf { it.bytes.toLong() }
    fun describe(): String = caches.joinToString(", ") { "${it.name}=${it.count}/${it.bytes / 1024}KB" }

    @Volatile var trims = 0; private set
    @Volatile var lastLevel = -1; private set

    fun onTrim(level: Int) {
        trims++; lastLevel = level
        @Suppress("DEPRECATION")
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> caches.forEach { it.clear() }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> caches.forEach { it.trimTo(0.5f) }
        }
        listeners.forEach { runCatching { it(level) } }
    }

    fun bytesOf(b: ImageBitmap): Int = (b.width.toLong() * b.height * 4).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
