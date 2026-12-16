package studio.luma

import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Size
import android.view.TextureView
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.PreviewView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

private val analysisWorker = Executors.newSingleThreadExecutor()

internal const val FACE_WIDTH = 360
internal const val FACE_HEIGHT = 480

// Inverse map from the upright viewfinder to a Y plane, including the
// front-camera reflection. Used if camera metadata has no sensor transform.
internal fun fallbackMap(w: Int, h: Int, degrees: Int, front: Boolean): FloatArray {
    val side = degrees == 90 || degrees == 270
    val scale = min(FACE_WIDTH.toFloat() / (if (side) h else w),
        FACE_HEIGHT.toFloat() / (if (side) w else h))
    val x = (if (front) -1f else 1f) / scale
    val y = 1f / scale
    val a = when (degrees) { 0 -> x; 180 -> -x; else -> 0f }
    val b = when (degrees) { 90 -> y; 270 -> -y; else -> 0f }
    val c = when (degrees) { 90 -> -x; 270 -> x; else -> 0f }
    val d = when (degrees) { 0 -> y; 180 -> -y; else -> 0f }
    return floatArrayOf(a, b, (w - a * FACE_WIDTH - b * FACE_HEIGHT) / 2,
        c, d, (h - c * FACE_WIDTH - d * FACE_HEIGHT) / 2)
}

internal class PreviewSample(val pixels: IntArray, val nv21: ByteArray? = null, val bitmap: Bitmap? = null)

private class Request(val sensor: Matrix?, val faces: Boolean, val deliver: (PreviewSample) -> Unit)

private fun sample(proxy: ImageProxy, request: Request, front: Boolean): PreviewSample {
    val w = proxy.width
    val h = proxy.height
    val sensorToBuffer = proxy.imageInfo.sensorToBufferTransformMatrix
    val m = if (request.sensor != null && !sensorToBuffer.isIdentity) {
        // The same mapping is used for the scene samples and face detector.
        // CameraX supplies sensor rotation, PreviewView scale and mirroring.
        val map = Matrix(request.sensor)
        map.postConcat(sensorToBuffer)
        FloatArray(9).also { map.getValues(it) }
    } else fallbackMap(w, h, proxy.imageInfo.rotationDegrees, front)
    val plane = proxy.planes[0]
    val data = plane.buffer
    val offset = data.position()
    val stride = plane.rowStride
    val step = plane.pixelStride
    fun luma(x: Int, y: Int): Int {
        val u = (x + .5f) * m[0] + (y + .5f) * m[1] + m[2]
        val v = (x + .5f) * m[3] + (y + .5f) * m[4] + m[5]
        if (u < 0 || v < 0 || u >= w || v >= h) return 16
        return data.get(offset + v.toInt() * stride + u.toInt() * step).toInt() and 255
    }
    // Copy only luma, with neutral chroma for ML Kit. This lets us release
    // the ImageProxy immediately, even when detection takes several frames.
    val nv21 = if (request.faces) {
        val area = FACE_WIDTH * FACE_HEIGHT
        ByteArray(area * 3 / 2).apply {
            for (y in 0 until FACE_HEIGHT) for (x in 0 until FACE_WIDTH)
                this[y * FACE_WIDTH + x] = luma(x, y).toByte()
            fill(128.toByte(), area)
        }
    } else null
    val pixels = IntArray(72 * 96) { index ->
        val x = (index % 72) * 5 + 2
        val y = (index / 72) * 5 + 2
        val value = if (nv21 == null) luma(x,y) else nv21[y * FACE_WIDTH + x].toInt() and 255
        ((value - 16) * 255 / 219).coerceIn(0,255) * 0x010101
    }
    return PreviewSample(pixels, nv21)
}

internal class PreviewSampler(private val front: Boolean) {
    private val request = AtomicReference<Request?>(null)
    val useCase = ImageAnalysis.Builder()
        .setResolutionSelector(ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(Size(640,480),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build().apply {
            setAnalyzer(analysisWorker) { proxy ->
                try {
                    val pending = request.getAndSet(null) ?: return@setAnalyzer
                    pending.deliver(sample(proxy, pending, front))
                } catch (failure: RuntimeException) {
                    android.util.Log.w("Luma", "Skipping invalid preview frame", failure)
                } finally {
                    proxy.close()
                }
            }
        }

    fun request(view: PreviewView, faces: Boolean, motionOnly: Boolean = false, deliver: (PreviewSample) -> Unit) {
        val inverse = Matrix()
        val sensor = if (view.sensorToViewTransform?.invert(inverse) == true) {
            inverse.preScale(view.width.toFloat() / FACE_WIDTH, view.height.toFloat() / FACE_HEIGHT)
            inverse
        } else null
        val next = Request(sensor, faces, deliver)
        // A movement check may be dropped on a slow stream. Never displace a full analysis.
        if (motionOnly) request.compareAndSet(null, next) else request.set(next)
    }

    fun cancel() { request.set(null) }
    fun release() { cancel(); useCase.clearAnalyzer() }
}

// RAW + JPEG and some vendor extensions cannot bind a third camera stream.
// Request a sized thumbnail directly, never the full PreviewView bitmap.
internal fun fallbackThumbnail(view: PreviewView, faces: Boolean): PreviewSample? {
    val texture = (0 until view.childCount).firstNotNullOfOrNull { view.getChildAt(it) as? TextureView }
        ?: return null
    if (!texture.isAvailable) return null
    val bitmap = texture.getBitmap(if (faces) FACE_WIDTH else 72, if (faces) FACE_HEIGHT else 96) ?: return null
    val small = if (faces) Bitmap.createScaledBitmap(bitmap, 72, 96, true) else bitmap
    val pixels = IntArray(72 * 96)
    small.getPixels(pixels,0,72,0,0,72,96)
    small.recycle()
    return PreviewSample(pixels, bitmap = if (faces) bitmap else null)
}
