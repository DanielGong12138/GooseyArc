// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Only a pointer starting off controls and the DS touch screen can own a boost. */
internal class BlankHold {
    private var owner: Long? = null
    private var startX = 0f
    private var startY = 0f
    fun clear() { owner = null }
    fun begin(id: Long, x: Float, y: Float): Boolean {
        if (owner != null) return false
        owner = id
        startX = x
        startY = y
        return true
    }
    fun release(id: Long, x: Float, y: Float, phase: Int, slop: Float): Boolean {
        if (owner != id) return false
        val dx = x - startX
        val dy = y - startY
        if (phase < 2 && dx * dx + dy * dy <= slop * slop) return false
        clear()
        return true
    }
}
