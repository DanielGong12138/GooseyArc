// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import xyz.goosegba.arc.engine.runtime.LocalLinkSession

internal class LinkDisplay(context: Context) : View(context) {
    private val pixels = IntArray(256 * 384)
    private val dimensions = IntArray(2)
    private var frame: Bitmap? = null
    private val destination = Rect()

    @Synchronized
    fun receive(session: LocalLinkSession, side: Int, host: LanTransport? = null) {
        check(session.readFrame(side, pixels, dimensions) > 0)
        if (side == 1) host?.offerFrame(pixels, dimensions[0], dimensions[1])
        postInvalidateOnAnimation()
    }

    @Synchronized
    fun remote(data: IntArray, w: Int, h: Int) {
        require(data.size == w * h && data.size <= pixels.size)
        dimensions[0] = w
        dimensions[1] = h
        data.copyInto(pixels)
        postInvalidateOnAnimation()
    }

    @Synchronized
    override fun onDraw(canvas: Canvas) {
        val w = dimensions[0]
        val h = dimensions[1]
        if (w <= 0 || h <= 0) return
        val image = frame?.takeIf { it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { frame = it }
        image.setPixels(pixels, 0, w, 0, 0, w, h)
        val scale = minOf(width.toFloat() / w, height.toFloat() / h)
        val left = (width - w * scale).toInt() / 2
        val top = (height - h * scale).toInt() / 2
        destination.set(left, top, width - left, height - top)
        canvas.drawBitmap(image, null, destination, null)
    }

    fun touch(x: Float, y: Float): Int {
        if (!destination.contains(x.toInt(),y.toInt())) return -1
        val col = ((x - destination.left) * 256 / destination.width()).toInt()
        val row = ((y - destination.top) * 384 / destination.height()).toInt() - 192
        return if (row in 0..191 && col in 0..255) row * 256 + col else -1
    }
}

/** Keep the latest point of an unsampled NDS touch for one poll, even after lift. */
internal class LinkPen {
    private var held = -1
    private var pending = -1

    @Synchronized fun update(point: Int) {
        held = point
        if (point >= 0) pending = point
    }

    @Synchronized fun read(): Int {
        val point = if (held >= 0) held else pending
        pending = -1
        return point
    }

    @Synchronized fun clear() {
        held = -1
        pending = -1
    }
}

internal class LinkPad {
    private val held = AtomicInteger()
    private val tapped = AtomicInteger()
    val pen = LinkPen()
    fun key(bit: Int, down: Boolean) {
        val mask = 1 shl bit
        if (down) tapped.getAndUpdate { it or mask }
        held.getAndUpdate { if (down) it or mask else it and mask.inv() }
    }
    fun buttons() = held.get() or tapped.getAndSet(0)
    fun clear() {
        held.set(0)
        tapped.set(0)
        pen.clear()
    }
}

/** One dedicated worker owns the two cores from opening to final save and teardown. */
internal class LinkRoom(context: Context, val games: List<LinkGame>) {
    private val app = context.applicationContext
    val nds = games.first().platform == "NDS"
    val displays = Array(2) { LinkDisplay(context) }
    val pads = Array(2) { LinkPad() }
    val sound = GameAudio().apply { muted = true }
    @Volatile var host: LanTransport? = null
    @Volatile var foreground = false
    @Volatile var exiting = false
    @Volatile var requested = true
    @Volatile var retry = false
    @Volatile var discard = false
    @Volatile var disposed = false
    var connected by mutableStateOf(false)
        private set
    var error by mutableStateOf(0)
        private set
    var ended by mutableStateOf(false)
        private set
    var running by mutableStateOf(false)
        private set

    private fun save(pair: LocalLinkSession, slots: List<LinkSlot>): Boolean {
        var ok = true
        slots.forEachIndexed { side, slot ->
            try { slot.persist(pair, side) } catch (_: Exception) { ok = false }
        }
        return ok
    }

    private fun checkpoint(pair: LocalLinkSession, slots: List<LinkSlot>) {
        while (!discard && !save(pair, slots)) {
            if (disposed || discard) return
            error = R.string.link_save_failed
            sound.pause()
            while (!disposed && !retry && !discard) LockSupport.parkNanos(25_000_000)
            if (disposed || discard) return
            retry = false
            error = 0
            if (foreground && !exiting) sound.resume()
        }
    }

    fun run() {
        try {
            LocalLinkSession(nds).use { pair ->
                val slots = games.mapIndexed { side, game -> LinkSlot.open(app, game, side, pair) }
                if (disposed || exiting) return
                pair.connect(true)
                connected = true
                val pcm = Array(2) { ShortArray(8192) }
                val mixed = ShortArray(8192)
                try {
                    sound.start(48000)
                    running = true
                    var next = System.nanoTime()
                    var saved = next
                    var paused = false
                    while (!disposed && !exiting) {
                        if (!foreground) {
                            if (!paused) {
                                paused = true
                                sound.pause()
                                pads.forEach { it.clear() }
                                checkpoint(pair, slots)
                            }
                            LockSupport.parkNanos(25_000_000)
                            continue
                        }
                        if (paused) {
                            sound.resume()
                            paused = false
                            next = System.nanoTime()
                        }
                        val connect = requested
                        if (connect != connected) {
                            pair.connect(connect)
                            connected = connect
                        }
                        val network = host
                        val guest = network?.takeIf { it.state == LanTransport.State.CONNECTED }?.readInput()
                        if (guest != null) pads[1].clear()
                        pair.step(pads[0].buttons(), guest?.buttons ?: pads[1].buttons(), pads[0].pen.read(), guest?.pen ?: pads[1].pen.read())
                        for (i in 0..1) displays[i].receive(pair, i, network)
                        val a = pair.readAudio(0, pcm[0])
                        val b = pair.readAudio(1, pcm[1])
                        val count = maxOf(a,b)
                        for (i in 0 until count) {
                            val one = if (i < a) pcm[0][i].toInt() else 0
                            val two = if (i < b) pcm[1][i].toInt() else 0
                            mixed[i] = ((one + two) / 2).toShort()
                        }
                        if (count > 0) sound.feed(mixed, count, 1)
                        val now = System.nanoTime()
                        if (now - saved >= 2_000_000_000L) {
                            checkpoint(pair, slots)
                            saved = now
                        }
                        next = maxOf(now, next + if (nds) 16_716_000L else 16_743_000L)
                        LockSupport.parkNanos(next - System.nanoTime())
                    }
                } finally {
                    try { sound.pause() } finally { checkpoint(pair, slots) }
                }
            }
        } catch (_: Exception) {
            error = R.string.link_failed
        } catch (_: UnsatisfiedLinkError) {
            error = R.string.link_failed
        } finally {
            host?.close()
            sound.stop()
            running = false
            ended = true
        }
    }
}
