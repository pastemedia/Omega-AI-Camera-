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
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** CameraX shares the graded stream between the viewfinder and the encoder. */
internal class CinemaEffect(
    private val grade: CinemaGrade,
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
    private val gl = CinemaGl()
    private val outputs = mutableMapOf<SurfaceOutput, EGLSurface>()
    private val inputs = linkedSetOf<SurfaceTexture>()
    private val cameraMatrix = FloatArray(16)
    private val transform = FloatArray(16)
    private var lastSample = -1L
    private var draining = false

    fun reframe() {
        if (!stopping.get()) handler.post { grade.reframe() }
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
            stream = SurfaceTexture(texture)
            stream.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            surface = Surface(stream)
            stream.setOnFrameAvailableListener({ frame(texture, it) }, handler)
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

    private fun frame(texture: Int, stream: SurfaceTexture) {
        if (stopping.get() || stream.isReleased) return
        try {
            stream.updateTexImage()
            // Drain retiring streams without mixing their frames into a new input.
            if (inputs.lastOrNull() !== stream || outputs.isEmpty()) return
            val time = stream.timestamp
            stream.getTransformMatrix(cameraMatrix)
            glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture)
            if (lastSample < 0 || time < lastSample || time - lastSample >= 160_000_000L) {
                grade.sample(gl.sample(cameraMatrix), time)
                lastSample = time
            }
            val params = grade.params(time)
            for ((output, window) in outputs) {
                output.updateTransformMatrix(transform, cameraMatrix)
                gl.present(window, output.size.width, output.size.height, transform, params, time)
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
private class CinemaGl {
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
        attachShader(GL_FRAGMENT_SHADER, FRAGMENT)
        glBindAttribLocation(program, 0, "aPosition")
        glLinkProgram(program)
        val linked = IntArray(1)
        glGetProgramiv(program, GL_LINK_STATUS, linked, 0)
        check(linked[0] == GL_TRUE) { glGetProgramInfoLog(program) }
        glUseProgram(program)
        matrix = glGetUniformLocation(program, "uTransform")
        params = glGetUniformLocation(program, "uGrade")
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

    fun sample(transform: FloatArray): ByteBuffer {
        select(pbuffer)
        glViewport(0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT)
        glUniformMatrix4fv(matrix, 1, false, transform, 0)
        glUniform1i(raw, 1)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        pixels.clear()
        glReadPixels(0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
        pixels.rewind()
        check(glGetError() == GL_NO_ERROR)
        return pixels
    }

    fun present(window: EGLSurface, width: Int, height: Int, transform: FloatArray, grade: FloatArray, time: Long) {
        select(window)
        glViewport(0, 0, width, height)
        glUniformMatrix4fv(matrix, 1, false, transform, 0)
        glUniform1i(raw, 0)
        glUniform4fv(params, 1, grade, 0)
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
    void main() {
        vec3 rgb = texture2D(uCamera, vTexture).rgb;
        gl_FragColor = vec4(uRaw ? rgb : cinema(rgb, uGrade), 1.0);
    }
"""
