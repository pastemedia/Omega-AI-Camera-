package studio.luma

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.roundToInt

private const val EDGE = 256
private const val AREA = EDGE * EDGE

private fun inferDepth(context: Context, photo: Bitmap): FloatArray {
    val model = context.assets.openFd("depth.tflite").use { fd ->
        FileInputStream(fd.fileDescriptor).use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        }
    }
    val frame = Bitmap.createScaledBitmap(photo, EDGE, EDGE, true)
    val pixels = IntArray(AREA)
    frame.getPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
    if (frame !== photo) frame.recycle()
    // Same RGB preprocessing as the MiDaS Android example for model_opt.tflite.
    val input = ByteBuffer.allocateDirect(AREA * 3 * 4).order(ByteOrder.nativeOrder())
    for (rgb in pixels) {
        input.putFloat(((rgb shr 16 and 255) - 115) / 58f)
        input.putFloat(((rgb shr 8 and 255) - 115) / 58f)
        input.putFloat(((rgb and 255) - 115) / 58f)
    }
    input.rewind()
    val output = ByteBuffer.allocateDirect(AREA * 4).order(ByteOrder.nativeOrder())
    Interpreter(model, Interpreter.Options().setNumThreads(2)).use { it.run(input, output) }
    output.rewind()
    return FloatArray(AREA).also { output.asFloatBuffer().get(it) }
}

internal fun depthFits(context: Context): Boolean =
    context.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true &&
        Runtime.getRuntime().maxMemory() >= 192L * 1024 * 1024

/**
 * Keep the subject sharp. Outside it, reduce blur on objects close to the
 * subject's estimated focal plane. Called after capture on the photo worker.
 * Takes ownership of the original mask and returns the mask to use and recycle.
 */
internal fun refinePortraitDepth(context: Context, photo: Bitmap, mask: Bitmap): Bitmap {
    if (!depthFits(context)) return mask
    return try {
        val depth = inferDepth(context, photo)
        if (depth.any { !it.isFinite() }) return mask
        val sorted = depth.sortedArray()
        val span = sorted[AREA * 95 / 100] - sorted[AREA / 20]
        if (span < 1e-4f) return mask
        val w = mask.width
        val h = mask.height
        val pixels = IntArray(w * h)
        mask.getPixels(pixels, 0, w, 0, 0, w, h)
        val subject = FloatArray(AREA)
        var count = 0
        for (y in 0 until EDGE) for (x in 0 until EDGE) {
            val alpha = pixels[(y * h / EDGE) * w + x * w / EDGE] and 255
            if (alpha >= 220) subject[count++] = depth[y * EDGE + x]
        }
        if (count < AREA / 200) return mask
        subject.sort(0, count)
        val focus = subject[count / 2]
        // Generate a small smooth focus map. Retain higher-resolution edges
        // from the person mask, including details missed by coarse depth.
        val plane = IntArray(AREA) { i ->
            val d = (abs(depth[i] - focus) / (.38f * span)).coerceIn(0f, 1f)
            val weight = (215f * (1f - d * d * (3f - 2f * d))).roundToInt()
            0xff000000.toInt() or weight
        }
        val raw = Bitmap.createBitmap(plane, EDGE, EDGE, Bitmap.Config.ARGB_8888)
        val map = Bitmap.createScaledBitmap(raw, w, h, true)
        if (raw !== map) raw.recycle()
        val row = IntArray(w)
        for (y in 0 until h) {
            map.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val p = y * w + x
                val a = pixels[p] and 255
                pixels[p] = 0xff000000.toInt() or (a + (255 - a) * (row[x] and 255) / 255)
            }
        }
        map.recycle()
        Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).also { mask.recycle() }
    } catch (failure: Exception) {
        Log.w("Luma", "Depth unavailable, using person segmentation", failure)
        mask
    } catch (failure: OutOfMemoryError) {
        // Model buffers are optional. Keep the already-computed person mask.
        Log.w("Luma", "Insufficient memory for depth, using person segmentation")
        mask
    } catch (failure: LinkageError) {
        Log.w("Luma", "LiteRT unavailable, using person segmentation", failure)
        mask
    }
}
