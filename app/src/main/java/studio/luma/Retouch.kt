package studio.luma

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import java.nio.FloatBuffer
import java.nio.LongBuffer

internal fun decodeRecipe(values: FloatArray): FloatArray? {
    if (values.size != 21 || values.any { !it.isFinite() }) return null
    // The first 17 outputs are sigmoid values from the quantized network.
    // Convert to the units in recipe_schema.json before blending at user strength.
    val recipe = FloatArray(21) { i ->
        val v = values[i].coerceIn(0f, 1f)
        when (i) {
            0 -> 4f * v - 2f
            in 1..5, 13, 14 -> 2f * v - 1f
            11, 12 -> .3f * v
            in 17..20 -> values[i].coerceIn(-1f, 1f)
            else -> v
        }
    }
    if ((7..10).any { recipe[it] < recipe[it - 1] }) return null
    return recipe
}

internal fun planarInput(pixels: IntArray): FloatArray {
    val result = FloatArray(3 * pixels.size)
    for (i in pixels.indices) {
        val c = pixels[i]
        result[i] = (c ushr 16 and 255) / 255f
        result[i + pixels.size] = (c ushr 8 and 255) / 255f
        result[i + pixels.size * 2] = (c and 255) / 255f
    }
    return result
}

// The session is reused while the camera is open. Inference and release are
// serialized so background style previews cannot race capture or teardown.
internal object Retouch {
    private const val EDGE = 224
    private var session: OrtSession? = null
    private var unavailable = false

    @Synchronized fun release() {
        runCatching { session?.close() }
        session = null
    }

    @Synchronized fun predict(context: Context, bitmap: Bitmap, style: PhotoStyle): FloatArray? {
        if (unavailable || context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true)
            return null
        return try {
            val env = OrtEnvironment.getEnvironment()
            val net = session ?: OrtSession.SessionOptions().use { options ->
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                options.setIntraOpNumThreads(2)
                val model = context.assets.open("adaptive_photo_mobile_int8_qdq.onnx").use { it.readBytes() }
                env.createSession(model, options).also { session = it }
            }
            val small = Bitmap.createScaledBitmap(bitmap, EDGE, EDGE, true)
            val pixels = IntArray(EDGE * EDGE)
            small.getPixels(pixels, 0, EDGE, 0, 0, EDGE, EDGE)
            if (small !== bitmap) small.recycle()
            val input = FloatBuffer.wrap(planarInput(pixels))
            val id = LongBuffer.wrap(longArrayOf(style.ordinal.toLong()))
            OnnxTensor.createTensor(env, input, longArrayOf(1, 3, 224, 224)).use { image ->
                OnnxTensor.createTensor(env, id, longArrayOf(1)).use { index ->
                    net.run(mapOf("image" to image, "style_id" to index), setOf("recipe_vector")).use { output ->
                        val buffer = (output[0] as OnnxTensor).floatBuffer
                        if (buffer.remaining() != 21) null else decodeRecipe(FloatArray(21).also { buffer.get(it) })
                    }
                }
            }
        } catch (error: Throwable) {
            if (error !is Exception && error !is LinkageError && error !is OutOfMemoryError) throw error
            Log.w("Luma", "Adaptive model unavailable, using scene statistics", error)
            unavailable = true
            release()
            null
        }
    }
}
