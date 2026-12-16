package studio.luma

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Size
import android.view.TextureView
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.PreviewView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.min

private val analysisWorker = Executors.newSingleThreadExecutor()

private val portrait = Size(360, 480)
private val landscape = Size(480, 360)
private val grid = Size(72, 96)

// The view, not the sensor mount, defines the aspect of an upright face.
internal fun faceSize(width: Int, height: Int): Size = if (width > height) landscape else portrait

// Scene analysis and coaching use a fixed grid of normalized view coordinates.
// Sample each cell centre in the upright image without stretching the ML Kit input.
internal inline fun sceneGrid(size: Size, read: (x: Int, y: Int) -> Int): IntArray =
    IntArray(grid.width * grid.height) { index ->
        val x = (2 * (index % grid.width) + 1) * size.width / (2 * grid.width)
        val y = (2 * (index / grid.width) + 1) * size.height / (2 * grid.height)
        read(x, y)
    }

// Inverse map from the upright viewfinder to a Y plane, including the
// front-camera reflection. Used if camera metadata has no sensor transform.
internal fun fallbackMap(w: Int, h: Int, degrees: Int, front: Boolean, size: Size = portrait): FloatArray {
    val side = degrees == 90 || degrees == 270
    val scale = min(size.width.toFloat() / (if (side) h else w),
        size.height.toFloat() / (if (side) w else h))
    val x = (if (front) -1f else 1f) / scale
    val y = 1f / scale
    val a = when (degrees) { 0 -> x; 180 -> -x; else -> 0f }
    val b = when (degrees) { 90 -> y; 270 -> -y; else -> 0f }
    val c = when (degrees) { 90 -> -x; 270 -> x; else -> 0f }
    val d = when (degrees) { 0 -> y; 180 -> -y; else -> 0f }
    return floatArrayOf(a, b, (w - a * size.width - b * size.height) / 2,
        c, d, (h - c * size.width - d * size.height) / 2)
}

internal class PreviewSample(
    val pixels: IntArray, size: Size, val nv21: ByteArray? = null, val bitmap: Bitmap? = null
) {
    val faceWidth = size.width
    val faceHeight = size.height
}

private class Request(
    val size: Size, val sensor: Matrix?, val faces: Boolean, val deliver: (PreviewSample) -> Unit
)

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
    } else fallbackMap(w, h, proxy.imageInfo.rotationDegrees, front, request.size)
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
    val width = request.size.width
    val height = request.size.height
    val nv21 = if (request.faces) {
        val area = width * height
        ByteArray(area * 3 / 2).apply {
            for (y in 0 until height) for (x in 0 until width)
                this[y * width + x] = luma(x, y).toByte()
            fill(128.toByte(), area)
        }
    } else null
    val pixels = sceneGrid(request.size) { x, y ->
        val value = if (nv21 == null) luma(x,y) else nv21[y * width + x].toInt() and 255
        ((value - 16) * 255 / 219).coerceIn(0,255) * 0x010101
    }
    return PreviewSample(pixels, request.size, nv21)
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
        val size = faceSize(view.width, view.height)
        val inverse = Matrix()
        val sensor = if (view.sensorToViewTransform?.invert(inverse) == true) {
            inverse.preScale(view.width.toFloat() / size.width, view.height.toFloat() / size.height)
            inverse
        } else null
        val next = Request(size, sensor, faces, deliver)
        // A movement check may be dropped on a slow stream. Never displace a full analysis.
        if (motionOnly) request.compareAndSet(null, next) else request.set(next)
    }

    fun cancel() { request.set(null) }
    fun release() { cancel(); useCase.clearAnalyzer() }
}

// Match PreviewView's texture correction and FIT_CENTER placement at thumbnail
// resolution. The texture can still be in the display's natural orientation.
internal class ThumbnailTransform(textureToView: Matrix, texture: Size, view: Size, target: Size) {
    private val axis = floatArrayOf(1f, 0f).also { textureToView.mapVectors(it) }
    private val quarterTurn = abs(axis[1]) > abs(axis[0])
    val source = if (quarterTurn) Size(target.height, target.width) else target
    val matrix = Matrix(textureToView).apply {
        preScale(texture.width.toFloat() / source.width, texture.height.toFloat() / source.height)
        postScale(target.width.toFloat() / view.width, target.height.toFloat() / view.height)
    }
}

// RAW + JPEG and some vendor extensions cannot bind a third camera stream.
// Request a sized thumbnail directly, never the full PreviewView bitmap.
internal fun fallbackThumbnail(view: PreviewView, faces: Boolean): PreviewSample? {
    val texture = (0 until view.childCount).firstNotNullOfOrNull { view.getChildAt(it) as? TextureView }
        ?: return null
    if (!texture.isAvailable || texture.width == 0 || texture.height == 0 || view.width == 0 || view.height == 0)
        return null
    val size = faceSize(view.width, view.height)
    val target = if (faces) size else grid
    val transform = texture.getTransform(null).apply {
        postConcat(texture.matrix)
        postTranslate(texture.left.toFloat(), texture.top.toFloat())
    }
    val mapping = ThumbnailTransform(transform, Size(texture.width, texture.height), Size(view.width, view.height), target)
    val raw = texture.getBitmap(mapping.source.width, mapping.source.height) ?: return null
    val bitmap = if (mapping.matrix.isIdentity) raw else try {
        Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(raw, mapping.matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        }
    } finally {
        raw.recycle()
    }
    val small = if (faces) Bitmap.createScaledBitmap(bitmap, grid.width, grid.height, true) else bitmap
    val pixels = IntArray(grid.width * grid.height)
    small.getPixels(pixels,0,grid.width,0,0,grid.width,grid.height)
    small.recycle()
    return PreviewSample(pixels, size, bitmap = if (faces) bitmap else null)
}
