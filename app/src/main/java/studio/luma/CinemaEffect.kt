package studio.luma

import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** SurfaceTexture can latch several frames at once, leaving callbacks for the same timestamp. */
internal class CinemaFrameOrder {
    private var current = 0L
    private var lastTime = -1L

    fun accept(input: Long, timeNs: Long): Boolean {
        if (timeNs < 0L || input < current || (input == current && timeNs <= lastTime)) return false
        // Switch only once a replacement produces a frame. A cancelled request may never do so.
        current = input
        lastTime = timeNs
        return true
    }
}

/** CameraX shares the graded stream between the viewfinder and the encoder. */
internal class CinemaEffect(
    private val grade: CinemaGrade,
    private val soft: SoftVideo?,
    private val onFailure: (Throwable) -> Unit
) : SurfaceProcessor, AutoCloseable {
    private val thread = HandlerThread("LumaCinema").apply { start() }
    private val handler = Handler(thread.looper)
    private val stopping = AtomicBoolean()
    private val executor = Executor { task ->
        // Late CameraX requests still need an explicit rejection after shutdown.
        if (!handler.post(task)) task.run()
    }
    val effect: CameraEffect = object : CameraEffect(
        CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE, executor, this@CinemaEffect, { stop(it) }
    ) {}

    // All EGL, model and surface state is confined to the render thread.
    private val gl = CinemaGl(soft != null)
    private val outputs = mutableMapOf<SurfaceOutput, EGLSurface>()
    private val inputs = mutableSetOf<SurfaceTexture>()
    private var inputId = 0L
    private val frameOrder = CinemaFrameOrder()
    private val cameraMatrix = FloatArray(16)
    private val transform = FloatArray(16)
    private var lastSample = -1L
    private var draining = false

    fun reframe() {
        if (!stopping.get()) handler.post {
            grade.reframe()
            soft?.reframe()
        }
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (stopping.get()) {
            request.willNotProvideSurface()
            return
        }
        var stream: SurfaceTexture? = null
        var surface: Surface? = null
        try {
            gl.initialize()
            val texture = gl.createTexture()
            val size = request.resolution
            stream = SurfaceTexture(texture)
            stream.setDefaultBufferSize(size.width, size.height)
            surface = Surface(stream)
            val id = ++inputId
            stream.setOnFrameAvailableListener({ frame(id, texture, size, it) }, handler)
            inputs.add(stream)
            request.provideSurface(surface, executor) {
                inputs.remove(stream)
                stream.setOnFrameAvailableListener(null)
                surface.release()
                stream.release()
                glDeleteTextures(1, intArrayOf(texture), 0)
                if (draining && inputs.isEmpty()) dispose()
            }
        } catch (e: RuntimeException) {
            stream?.let { inputs.remove(it) }
            surface?.release()
            stream?.release()
            request.willNotProvideSurface()
            stop(e)
        }
    }

    override fun onOutputSurface(output: SurfaceOutput) {
        if (stopping.get()) {
            output.close()
            return
        }
        try {
            gl.initialize()
            val surface = output.getSurface(executor) { releaseOutput(output) }
            outputs[output] = gl.attach(surface)
        } catch (e: RuntimeException) {
            output.close()
            stop(e)
        }
    }

    private fun releaseOutput(output: SurfaceOutput) {
        val window = outputs.remove(output) ?: return
        gl.detach(window)
        output.close()
    }

    private fun frame(id: Long, texture: Int, size: Size, stream: SurfaceTexture) {
        if (stopping.get() || stream.isReleased) return
        try {
            stream.updateTexImage()
            val time = stream.timestamp
            // Drain retiring streams but never resume one if its replacement closes first.
            if (!frameOrder.accept(id, time) || outputs.isEmpty()) return
            stream.getTransformMatrix(cameraMatrix)
            gl.bindInput(texture, size)
            if (lastSample < 0 || time < lastSample || time - lastSample >= 160_000_000L) {
                val rgba = gl.sample(cameraMatrix)
                grade.sample(rgba, time)
                soft?.sample(rgba, time)
                lastSample = time
            }
            val params = grade.params(time)
            val softParams = soft?.params(time)
            for ((output, window) in outputs) {
                output.updateTransformMatrix(transform, cameraMatrix)
                gl.present(window, output.size, transform, params, softParams, time)
            }
        } catch (e: RuntimeException) {
            stop(e)
        }
    }

    override fun close() = stop(null)

    private fun stop(error: Throwable?) {
        if (!stopping.compareAndSet(false, true)) return
        if (error != null) Handler(Looper.getMainLooper()).post { onFailure(error) }
        handler.post {
            outputs.keys.toList().forEach(::releaseOutput)
            // The camera owns each input until its provideSurface callback.
            draining = true
            if (inputs.isEmpty()) dispose()
        }
    }

    private fun dispose() {
        gl.close()
        thread.quitSafely()
    }
}

private const val SAMPLE_WIDTH = 32
private const val SAMPLE_HEIGHT = 18

/** Private SDR EGL context. Only the small ungraded pbuffer crosses to the CPU. */
private class CinemaGl(private val softEnabled: Boolean) {
    private var display = EGL_NO_DISPLAY
    private lateinit var config: EGLConfig
    private var context = EGL_NO_CONTEXT
    private var pbuffer = EGL_NO_SURFACE
    private var current = EGL_NO_SURFACE
    private val pixels = ByteBuffer.allocateDirect(SAMPLE_WIDTH * SAMPLE_HEIGHT * 4)
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); rewind() }
    private var matrix = -1
    private var params = -1
    private var softParams = -1
    private var texel = -1
    private var raw = -1

    fun initialize() {
        if (context != EGL_NO_CONTEXT) return
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(display != EGL_NO_DISPLAY && eglInitialize(display, version, 0, version, 1))
        val attributes = intArrayOf(
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT or EGL_PBUFFER_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, EGL_TRUE, EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        check(eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0))
        config = checkNotNull(configs[0]) { "No recordable SDR configuration" }
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE), 0)
        check(context != EGL_NO_CONTEXT)
        pbuffer = eglCreatePbufferSurface(display, config,
            intArrayOf(EGL_WIDTH, SAMPLE_WIDTH, EGL_HEIGHT, SAMPLE_HEIGHT, EGL_NONE), 0)
        check(pbuffer != EGL_NO_SURFACE)
        select(pbuffer)

        val program = glCreateProgram()
        fun attachShader(type: Int, source: String) {
            val shader = glCreateShader(type)
            glShaderSource(shader, source)
            glCompileShader(shader)
            val status = IntArray(1)
            glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0)
            check(status[0] == GL_TRUE) { glGetShaderInfoLog(shader) }
            glAttachShader(program, shader)
            glDeleteShader(shader)
        }
        attachShader(GL_VERTEX_SHADER, VERTEX)
        // Compile out all neighbourhood taps when Soft light is disabled.
        attachShader(GL_FRAGMENT_SHADER, if (softEnabled) "#define SOFT_LIGHT\n$FRAGMENT" else FRAGMENT)
        glBindAttribLocation(program, 0, "aPosition")
        glLinkProgram(program)
        val linked = IntArray(1)
        glGetProgramiv(program, GL_LINK_STATUS, linked, 0)
        check(linked[0] == GL_TRUE) { glGetProgramInfoLog(program) }
        glUseProgram(program)
        matrix = glGetUniformLocation(program, "uTransform")
        params = glGetUniformLocation(program, "uGrade")
        if (softEnabled) {
            softParams = glGetUniformLocation(program, "uSoft")
            texel = glGetUniformLocation(program, "uTexel")
            check(softParams >= 0 && texel >= 0) { "Missing Soft light uniforms" }
        }
        raw = glGetUniformLocation(program, "uRaw")
        glUniform1i(glGetUniformLocation(program, "uCamera"), 0)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, quad)
        check(glGetError() == GL_NO_ERROR)
    }

    fun createTexture(): Int {
        val ids = IntArray(1)
        glGenTextures(1, ids, 0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, ids[0])
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        check(glGetError() == GL_NO_ERROR)
        return ids[0]
    }

    fun attach(surface: Surface): EGLSurface =
        eglCreateWindowSurface(display, config, surface, intArrayOf(EGL_NONE), 0).also {
            check(it != EGL_NO_SURFACE) { "Unable to create video surface" }
        }

    fun detach(window: EGLSurface) {
        if (current == window) {
            current = if (eglMakeCurrent(display, pbuffer, pbuffer, context)) pbuffer else EGL_NO_SURFACE
        }
        eglDestroySurface(display, window)
    }

    private fun select(surface: EGLSurface) {
        if (current == surface) return
        check(eglMakeCurrent(display, surface, surface, context))
        current = surface
    }

    fun bindInput(texture: Int, size: Size) {
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture)
        // Offsets in camera texture axes, independent of the output rotation and size.
        if (softEnabled) glUniform2f(texel, 1f / size.width, 1f / size.height)
    }

    fun sample(transform: FloatArray): ByteBuffer {
        select(pbuffer)
        glViewport(0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT)
        glUniformMatrix4fv(matrix, 1, false, transform, 0)
        glUniform1i(raw, 1)
        if (softEnabled) glDisable(GL_DITHER) // Preserve the packed measurement byte.
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        if (softEnabled) glEnable(GL_DITHER)
        pixels.clear()
        glReadPixels(0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
        pixels.rewind()
        check(glGetError() == GL_NO_ERROR)
        return pixels
    }

    fun present(window: EGLSurface, size: Size, transform: FloatArray,
                grade: FloatArray, soft: FloatArray?, time: Long) {
        select(window)
        glViewport(0, 0, size.width, size.height)
        glUniformMatrix4fv(matrix, 1, false, transform, 0)
        glUniform1i(raw, 0)
        glUniform4fv(params, 1, grade, 0)
        if (soft != null) glUniform3fv(softParams, 1, soft, 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        check(glGetError() == GL_NO_ERROR)
        check(EGLExt.eglPresentationTimeANDROID(display, window, time))
        check(eglSwapBuffers(display, window))
    }

    fun close() {
        if (display == EGL_NO_DISPLAY) return
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
        if (pbuffer != EGL_NO_SURFACE) eglDestroySurface(display, pbuffer)
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
        eglTerminate(display)
        eglReleaseThread()
    }
}

private const val VERTEX = """
    attribute vec2 aPosition;
    uniform mat4 uTransform;
    varying highp vec2 vTexture;
    void main() {
        gl_Position = vec4(aPosition, 0.0, 1.0);
        vTexture = (uTransform * vec4(aPosition * 0.5 + 0.5, 0.0, 1.0)).xy;
    }
"""

private const val FRAGMENT = """
    #extension GL_OES_EGL_image_external : require
    precision highp float;
    varying highp vec2 vTexture;
    uniform highp samplerExternalOES uCamera;
    uniform vec4 uGrade;
    uniform bool uRaw;
    ${CinemaGrade.GLSL}

    #ifdef SOFT_LIGHT
    uniform vec2 uTexel;
    uniform vec3 uSoft; // shadow lift, noise sigma, smoothing strength

    float luma8(vec3 rgb) {
        vec3 bytes = floor(rgb * 255.0 + 0.5);
        return floor(dot(bytes, vec3(77.0, 150.0, 29.0)) / 256.0);
    }

    // The five low bits measure centre residual and the high three measure edges.
    float measurement(vec3 c, vec3 n, vec3 s, vec3 w, vec3 e) {
        float yn = luma8(n), ys = luma8(s), yw = luma8(w), ye = luma8(e);
        float detail = min(31.0, floor(abs(luma8(c) - 0.25*(yn + ys + yw + ye)) + 0.5));
        float gradient = min(7.0, floor((abs(yn - ys) + abs(yw - ye)) / 8.0));
        return (detail + 32.0*gradient) / 255.0;
    }

    vec3 weightedDelta(vec3 delta, float scale) {
        vec3 d = abs(delta);
        float k = max(max(d.r, d.g), d.b) * scale;
        float k2 = k * k;
        return delta / (1.0 + k2*k2);
    }
    #endif

    void main() {
        vec3 rgb = texture2D(uCamera, vTexture).rgb;
        float alpha = 1.0;
        #ifdef SOFT_LIGHT
        if (uRaw || uSoft.z > 0.0) {
            vec2 dy = vec2(0.0, uTexel.y);
            vec2 dx = vec2(uTexel.x, 0.0);
            // At 1080p the 32 x 18 grid falls between texels. Measure the noise
            // on pixel centres, keeping the linear RGB sample for CinemaGrade.
            vec2 pos = uRaw ? (floor(vTexture / uTexel + 0.001) + 0.5) * uTexel : vTexture;
            vec3 n = texture2D(uCamera, pos + dy).rgb;
            vec3 s = texture2D(uCamera, pos - dy).rgb;
            vec3 w = texture2D(uCamera, pos - dx).rgb;
            vec3 e = texture2D(uCamera, pos + dx).rgb;
            if (uRaw) {
                alpha = measurement(texture2D(uCamera, pos).rgb, n, s, w, e);
            } else {
                float scale = 255.0 / (8.0 + 2.6*uSoft.y);
                rgb += 0.25*uSoft.z*(weightedDelta(n-rgb, scale) + weightedDelta(s-rgb, scale)
                                  + weightedDelta(w-rgb, scale) + weightedDelta(e-rgb, scale));
            }
        }
        if (!uRaw) rgb += rgb*(1.0-rgb)*(uSoft.x*(1.30-0.65*rgb) + 0.12*(1.0-2.0*rgb));
        #endif
        gl_FragColor = vec4(uRaw ? rgb : cinema(rgb, uGrade), alpha);
    }
"""
