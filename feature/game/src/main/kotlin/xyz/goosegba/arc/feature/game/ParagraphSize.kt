// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** A dense page often fits at the height limit. Try that one layout first.
 * For wrapping, replay the original full search without measuring it twice. */
internal inline fun <T : Any> fitParagraphSize(
    maxSize: Int, heightFirst: Boolean, heightFits: (Int) -> Boolean, layoutAt: (Int) -> T?,
): T? {
    var rejected = 0
    if (heightFirst && maxSize >= 4) {
        var lo = 2
        var hi = maxSize
        while (lo <= hi) {
            val size = (lo + hi) / 2
            if (heightFits(size)) lo = size + 1 else hi = size - 1
        }
        if (hi < 2) return null
        layoutAt(hi)?.let { return it }
        rejected = hi
    }
    var lo = 2
    var hi = maxSize
    var best: T? = null
    while (lo <= hi) {
        val size = (lo + hi) / 2
        val layout = if (size != rejected && heightFits(size)) layoutAt(size) else null
        if (layout != null) {
            best = layout
            lo = size + 1
        } else hi = size - 1
    }
    return best
}
