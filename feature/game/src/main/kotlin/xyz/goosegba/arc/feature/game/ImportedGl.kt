// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.EGLExt.EGL_OPENGL_ES3_BIT_KHR
import android.opengl.GLES20.*
import android.opengl.GLES30.GL_ACTIVE_UNIFORM_BLOCKS
import android.opengl.GLUtils
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Age 0 is the current input. Missing earlier pictures sample the first real frame.
 * Repainting a paused frame (e.g. OCR) must not push it into the history twice. */
internal class FrameHistory(val depth: Int) {
    init { require(depth in 1..ShaderPass.MAX_HISTORY) }
    private var last = -1L
    private var timeline = 0
    private var head = 0
    private var available = 0

    fun reset() { last = -1L; head = 0; available = 0 }

    fun advance(frameNo: Long, sequence: Int) {
        if (timeline != sequence || frameNo < last) reset()
        if (last != -1L && frameNo != last) {
            head = (head + 1) % (depth + 1)
            available = minOf(available + 1, depth)
        }
        timeline = sequence
        last = frameNo
    }

    fun slot(age: Int): Int {
        require(age in 0..depth)
        return (head - minOf(age, available) + depth + 1) % (depth + 1)
    }
}

/**
 * One isolated, single-pass GLES context. All calls, including close, belong to the
 * same display worker. The caller must copy the result before rendering another screen.
 */
internal class ImportedGl : Closeable {
    private var current: ShaderPass? = null
    private var display = EGL_NO_DISPLAY
    private var config: EGLConfig? = null
    private var context = EGL_NO_CONTEXT
    private var surface = EGL_NO_SURFACE
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var program = 0
    private val sizes = mutableMapOf<String, Int>()
    private var history: FrameHistory? = null
    private var textures = IntArray(0)
    private var allocated = BooleanArray(0)
    private var sourceLeft = 0
    private var sourceTop = 0
    private var input: Bitmap? = null
    private var canvas: Canvas? = null
    private val crop = Rect()
    private var pixels: ByteBuffer? = null
    private var output: Bitmap? = null

    fun check(shader: ShaderPass): Boolean = guarded(shader) {
        prepare(shader, 1, 1)
        true
    } ?: false

    fun render(shader: ShaderPass, frame: Bitmap, region: Rect, width: Int, height: Int,
               nowNanos: Long = System.nanoTime(), frameNo: Long = nowNanos, timeline: Int = 0): Bitmap? {
        if (frame.isRecycled || region.isEmpty || region.left < 0 || region.top < 0 ||
            region.right > frame.width || region.bottom > frame.height ||
            !fits(region.width(), region.height()) || !fits(width, height) ||
            region.width() * region.height() * (shader.history + 1) > 2_097_152) return null
        return guarded(shader) {
            prepare(shader, width, height)
            upload(frame, region, frameNo, timeline)
            val w = region.width().toFloat()
            val h = region.height().toFloat()
            sizes["rubyInputSize"]?.let { glUniform2f(it, w, h) }
            sizes["rubyTextureSize"]?.let { glUniform2f(it, w, h) }
            sizes["rubyOutputSize"]?.let { glUniform2f(it, width.toFloat(), height.toFloat()) }
            sizes["u_texture_size"]?.let { glUniform4f(it, w, h, 1f / w, 1f / h) }
            sizes["rubyTime"]?.let { glUniform1f(it, shader.elapsedSeconds(nowNanos)) }
            glViewport(0, 0, width, height)
            glColorMask(true, true, true, true)
            glClear(GL_COLOR_BUFFER_BIT)
            glColorMask(true, true, true, false)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            readBack(width, height)
        }
    }

    private fun fits(w: Int, h: Int) = w in 1..2048 && h in 1..2048 && w * h <= 2_097_152

    // A rejected pass must not trigger a compilation attempt for every subsequent frame.
    // Never log compiler diagnostics: they can contain the user's source.
    private inline fun <T> guarded(shader: ShaderPass, block: () -> T): T? {
        if (current == shader && program == 0) return null
        try {
            return block()
        } catch (_: RuntimeException) {
            // EGL, compiler, bitmap or argument failure.
        } catch (_: OutOfMemoryError) {
            // Release native buffers and let the caller display the unfiltered frame.
        }
        close()
        current = shader
        return null
    }

    private fun prepare(shader: ShaderPass, width: Int, height: Int) {
        if (current != shader) {
            close()
            current = shader
            val fragment = shader.fragment
            val vertex = shader.vertex
            require(fragment.length in 1..65_536 && (vertex == null || vertex.length in 1..65_536))
            require('\u0000' !in fragment && (vertex == null || '\u0000' !in vertex))
            val es3 = VERSION_300.containsMatchIn(fragment)
            openContext(es3)
            makeCurrent(width, height)
            program = glCreateProgram()
            check(program != 0)
            attach(GL_VERTEX_SHADER, vertex ?: if (es3) VERTEX_300 else VERTEX_100)
            attach(GL_FRAGMENT_SHADER, fragment)
            glLinkProgram(program)
            check(parameter(GL_LINK_STATUS) == GL_TRUE)
            glUseProgram(program)
            bindInputs(es3, shader.history)
            if (shader.history > 0) history = FrameHistory(shader.history)
            textures = IntArray(shader.history + 1)
            allocated = BooleanArray(textures.size)
            glGenTextures(textures.size, textures, 0)
            val filter = if (shader.linear) GL_LINEAR else GL_NEAREST
            for (texture in textures) {
                check(texture != 0)
                glBindTexture(GL_TEXTURE_2D, texture)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            }
            glDisable(GL_DITHER)
            glClearColor(0f, 0f, 0f, 1f)
            check(glGetError() == GL_NO_ERROR)
        } else {
            makeCurrent(width, height)
        }
    }

    private fun openContext(es3: Boolean) {
        val d = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(d != EGL_NO_DISPLAY && eglInitialize(d, null, 0, null, 0))
        display = d
        val attributes = intArrayOf(
            EGL_RENDERABLE_TYPE, if (es3) EGL_OPENGL_ES3_BIT_KHR else EGL_OPENGL_ES2_BIT,
            EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        check(eglChooseConfig(d, attributes, 0, configs, 0, 1, IntArray(1), 0))
        config = checkNotNull(configs[0])
        context = eglCreateContext(d, config, EGL_NO_CONTEXT,
            intArrayOf(EGL_CONTEXT_CLIENT_VERSION, if (es3) 3 else 2, EGL_NONE), 0)
        check(context != EGL_NO_CONTEXT)
    }

    private fun makeCurrent(w: Int, h: Int) {
        if (w > surfaceWidth || h > surfaceHeight) {
            // Keep a sufficiently large surface for alternating NDS screens when possible.
            val mw = maxOf(w, surfaceWidth)
            val mh = maxOf(h, surfaceHeight)
            surfaceWidth = if (fits(mw, mh)) mw else w
            surfaceHeight = if (fits(mw, mh)) mh else h
            val next = eglCreatePbufferSurface(display, config,
                intArrayOf(EGL_WIDTH, surfaceWidth, EGL_HEIGHT, surfaceHeight, EGL_NONE), 0)
            check(next != EGL_NO_SURFACE)
            if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface)
            surface = next
        }
        if (eglGetCurrentContext() != context || eglGetCurrentSurface(EGL_DRAW) != surface)
            check(eglMakeCurrent(display, surface, surface, context))
    }

    private fun attach(kind: Int, source: String) {
        val id = glCreateShader(kind)
        check(id != 0)
        try {
            glShaderSource(id, source)
            glCompileShader(id)
            val status = IntArray(1)
            glGetShaderiv(id, GL_COMPILE_STATUS, status, 0)
            check(status[0] == GL_TRUE)
            glAttachShader(program, id)
        } finally {
            glDeleteShader(id)
        }
    }

    private fun parameter(name: Int): Int {
        val result = IntArray(1)
        glGetProgramiv(program, name, result, 0)
        return result[0]
    }

    private fun bindInputs(es3: Boolean, historyDepth: Int) {
        if (es3) check(parameter(GL_ACTIVE_UNIFORM_BLOCKS) == 0)
        val size = IntArray(1)
        val type = IntArray(1)
        var sampler = false
        var hasHistory = false
        val uniforms = parameter(GL_ACTIVE_UNIFORMS)
        check(uniforms in 1..7)
        repeat(uniforms) {
            val name = glGetActiveUniform(program, it, size, 0, type, 0)
            val location = glGetUniformLocation(program, name)
            check(location >= 0)
            if (name == "historyTexture[0]" || name == "historyTexture") {
                // Unused trailing indices may have been optimized out by the driver.
                check(!hasHistory && type[0] == GL_SAMPLER_2D && size[0] in 1..historyDepth)
                val units = IntArray(1)
                glGetIntegerv(GL_MAX_TEXTURE_IMAGE_UNITS, units, 0)
                check(units[0] >= historyDepth + 1)
                glUniform1iv(location, size[0], IntArray(size[0]) { it + 1 }, 0)
                hasHistory = true
                return@repeat
            }
            check(size[0] == 1)
            when (name) {
                "rubyTexture", "sampler0" -> {
                    check(!sampler && type[0] == GL_SAMPLER_2D)
                    sampler = true
                    glUniform1i(location, 0)
                }
                "rubyTextureSize", "rubyInputSize", "rubyOutputSize", "u_texture_size" -> {
                    check(type[0] == if (name == "u_texture_size") GL_FLOAT_VEC4 else GL_FLOAT_VEC2)
                    sizes[name] = location
                }
                "rubyTime" -> {
                    check(type[0] == GL_FLOAT)
                    sizes[name] = location
                }
                else -> error("Unsupported uniform")
            }
        }
        check(sampler && hasHistory == (historyDepth > 0))

        // First Android row uploads to v=0 and reads back from y=0, so neither needs flipping.
        val quad = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer()
        quad.put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f,
                              -1f,  1f, 0f, 1f, 1f,  1f, 1f, 1f)).rewind()
        val buffer = IntArray(1)
        glGenBuffers(1, buffer, 0)
        check(buffer[0] != 0)
        glBindBuffer(GL_ARRAY_BUFFER, buffer[0])
        glBufferData(GL_ARRAY_BUFFER, 64, quad, GL_STATIC_DRAW)
        var position = false
        val attributes = parameter(GL_ACTIVE_ATTRIBUTES)
        check(attributes in 1..2)
        repeat(attributes) {
            val name = glGetActiveAttrib(program, it, size, 0, type, 0)
            val location = glGetAttribLocation(program, name)
            check(size[0] == 1 && location >= 0 && type[0] == GL_FLOAT_VEC2)
            val offset = when (name) {
                "aPosition", "a_vertex_coordinate" -> {
                    check(!position)
                    position = true
                    0
                }
                "aTexCoord", "a_texcoord" -> 8
                else -> error("Unsupported attribute")
            }
            glEnableVertexAttribArray(location)
            glVertexAttribPointer(location, 2, GL_FLOAT, false, 16, offset)
        }
        check(position)
    }

    fun resetHistory() { history?.reset() }

    private fun upload(frame: Bitmap, region: Rect, frameNo: Long, timeline: Int) {
        // Upload only the requested screen. A neighbour tap at the edge cannot sample the other one.
        val resize = input == null || crop.width() != region.width() || crop.height() != region.height()
        if (resize) {
            allocated.fill(false)
            input?.recycle()
            crop.set(0, 0, region.width(), region.height())
            input = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
            canvas = Canvas(checkNotNull(input))
        }
        val bitmap = checkNotNull(input)
        bitmap.eraseColor(0xff000000.toInt())
        checkNotNull(canvas).drawBitmap(frame, region, crop, null)
        val ring = history
        var slot = 0
        if (ring != null) {
            if (resize || sourceLeft != region.left || sourceTop != region.top) ring.reset()
            sourceLeft = region.left
            sourceTop = region.top
            ring.advance(frameNo, timeline)
            slot = ring.slot(0)
            // Rebind existing textures. Only one native-size picture is uploaded per screen.
            for (age in ring.depth downTo 0) {
                glActiveTexture(GL_TEXTURE0 + age)
                glBindTexture(GL_TEXTURE_2D, textures[ring.slot(age)])
            }
        }
        if (!allocated[slot]) {
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
            allocated[slot] = true
        } else GLUtils.texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, bitmap)
    }

    private fun readBack(w: Int, h: Int): Bitmap {
        val bytes = w * h * 4
        if ((pixels?.capacity() ?: 0) < bytes) {
            output?.recycle()
            pixels = ByteBuffer.allocateDirect(bytes)
            output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        val dst = checkNotNull(output)
        if (dst.width != w || dst.height != h) dst.reconfigure(w, h, Bitmap.Config.ARGB_8888)
        val buf = checkNotNull(pixels)
        buf.clear()
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, buf)
        check(glGetError() == GL_NO_ERROR)
        buf.rewind()
        dst.copyPixelsFromBuffer(buf)
        return dst
    }

    override fun close() {
        // All GL objects belong to this unshared context and die with it, including partial links.
        if (display != EGL_NO_DISPLAY) {
            if (context != EGL_NO_CONTEXT && eglGetCurrentContext() == context)
                eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
            if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface)
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
            eglTerminate(display)
        }
        surface = EGL_NO_SURFACE
        context = EGL_NO_CONTEXT
        display = EGL_NO_DISPLAY
        config = null
        surfaceWidth = 0
        surfaceHeight = 0
        program = 0
        history = null
        textures = IntArray(0)
        allocated = BooleanArray(0)
        sizes.clear()
        canvas = null
        input?.recycle()
        output?.recycle()
        input = null
        output = null
        pixels = null
        current = null
    }

    private companion object {
        val VERSION_300 = Regex("""(?m)^\s*#\s*version\s+300\s+es\b""")
        const val VERTEX_100 = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() { vTexCoord = aTexCoord; gl_Position = vec4(aPosition, 0.0, 1.0); }
        """
        const val VERTEX_300 = """#version 300 es
            in vec2 aPosition;
            in vec2 aTexCoord;
            out vec2 vTexCoord;
            void main() { vTexCoord = aTexCoord; gl_Position = vec4(aPosition, 0.0, 1.0); }
        """
    }
}
