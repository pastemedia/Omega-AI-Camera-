package studio.luma

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val SIDE = 24
private const val INPUTS = 12
private const val HIDDEN = 20
private const val FILTER_SIZE = 256
internal const val NOISE_FILE = "luma_noise_v1.bin"

/** Offline inference. No camera images, user identifiers or EXIF data are retained. */
internal object NoiseReduction {
    private var model: NoiseModel? = null

    @Synchronized
    fun prepare(context: Context, photo: Bitmap, onUnavailable: () -> Unit = {}): NoiseFilter? {
        if (min(photo.width, photo.height) < SIDE) {
            onUnavailable()
            return null
        }
        return try {
            val net = model ?: NoiseModel.decode(context.assets.open(NOISE_FILE).use { it.readBytes() })
                .also { model = it }
            net.filter(photo.width, photo.height) { x, y, dest ->
                photo.getPixels(dest, 0, SIDE, x, y, SIDE, SIDE)
            }
        } catch (e: Exception) {
            // Damaged or missing optional weights must never prevent capture.
            Log.w("Luma", "Skipping noise reduction", e)
            onUnavailable()
            null
        }
    }
}

/** A 12→20→1 network selects one of 16 learned neighbourhood filters per photo. */
internal class NoiseModel private constructor(
    private val mean: FloatArray, private val scale: FloatArray,
    private val weights: FloatArray, private val bias: FloatArray,
    private val head: FloatArray, private val intercept: Float,
    private val table: ByteArray
) {
    companion object {
        fun decode(bytes: ByteArray): NoiseModel {
            val params = INPUTS * 2 + HIDDEN * (INPUTS + 2) + 1
            val size = 4 + 4 * params + FILTER_SIZE * 16
            require(bytes.size == size + 32)
            val sha = MessageDigest.getInstance("SHA-256")
            sha.update(bytes, 0, size)
            require(MessageDigest.isEqual(sha.digest(), bytes.copyOfRange(size, bytes.size)))
            val input = ByteBuffer.wrap(bytes)
            require(input.int == 0x4c4e5231) // LNR1, big-endian, see training/train.py
            fun floats(count: Int) = FloatArray(count) { input.float.also { require(it.isFinite()) } }
            val mean = floats(INPUTS)
            val sd = floats(INPUTS)
            require(sd.all { it > 0f })
            return NoiseModel(mean, sd, floats(HIDDEN * INPUTS), floats(HIDDEN), floats(HIDDEN),
                floats(1)[0], ByteArray(FILTER_SIZE * 16).also { input.get(it) })
        }
    }

    fun filter(width: Int, height: Int, read: (Int, Int, IntArray) -> Unit): NoiseFilter? {
        if (width < SIDE || height < SIDE) return null
        val input = features(width, height, read)
        // Strong coherent gradients in the quieter tiles are likely real texture.
        val textureLimit = 1.4 * (2.25 * input[0] - input[3])
        val limit = min(input[0] * 1.6 + .5, textureLimit)
        for (i in input.indices) input[i] = (input[i] - mean[i]) / scale[i]
        var output = intercept
        for (i in 0 until HIDDEN) {
            var sum = bias[i]
            for (j in input.indices) sum += input[j] * weights[i * INPUTS + j]
            output += max(0f, sum) * head[i]
        }
        val bucket = min(output.toDouble(), limit).roundToInt().coerceIn(0, 15)
        return if (bucket < 2) null else NoiseFilter(bucket, table)
    }

    // Use quantiles rather than a single mean so a textured subject does not
    // dominate the estimate. Compute at capture resolution, before colour grading.
    private fun features(width: Int, height: Int, read: (Int, Int, IntArray) -> Unit): FloatArray {
        val stats = Array(4) { FloatArray(49) }
        val pixels = IntArray(SIDE * SIDE)
        val y = IntArray(pixels.size)
        val chroma = IntArray(pixels.size)
        val count = (SIDE - 2) * (SIDE - 2)
        for (k in 0 until 49) {
            read((2 * (k % 7) + 1) * (width - SIDE) / 14,
                (2 * (k / 7) + 1) * (height - SIDE) / 14, pixels)
            for (i in pixels.indices) {
                val rgb = pixels[i]
                y[i] = luminance(rgb)
                chroma[i] = (rgb shr 16 and 255) - (rgb and 255)
            }
            var lap = 0
            var grad = 0
            var diag = 0
            var color = 0
            for (row in 1 until SIDE - 1) for (col in 1 until SIDE - 1) {
                val p = row * SIDE + col
                val up = p - SIDE
                val down = p + SIDE
                lap += abs(4*y[p] - y[up] - y[down] - y[p-1] - y[p+1])
                grad += abs(y[up] - y[down]) + abs(y[p-1] - y[p+1])
                diag += abs(y[p] + y[up-1] - y[up] - y[p-1])
                color += abs(4*chroma[p] - chroma[up] - chroma[down] - chroma[p-1] - chroma[p+1])
            }
            stats[0][k] = lap / (4f * count)
            stats[1][k] = grad / (2f * count)
            stats[2][k] = diag / (2f * count)
            stats[3][k] = color / (4f * count)
        }
        for (stat in stats) stat.sort()
        val ranks = intArrayOf(9, 24, 39)
        return FloatArray(INPUTS) { stats[it / 3][ranks[it % 3]] }
    }
}

/** Only scalar operations and one weight lookup in the per-pixel path. */
internal class NoiseFilter(val bucket: Int, private val table: ByteArray) {
    fun restore(center: Int, north: Int, south: Int, west: Int, east: Int): Int {
        val avg = average4(north, south, west, east)
        val r = center shr 16 and 255
        val g = center shr 8 and 255
        val b = center and 255
        val dr = (avg shr 16 and 255) - r
        val dg = (avg shr 8 and 255) - g
        val db = (avg and 255) - b
        val peak = maxOf(abs(dr), abs(dg), abs(db))
        if (peak >= 64 || peak == 0) return center
        val grad = abs(luminance(north) - luminance(south)) + abs(luminance(west) - luminance(east))
        val detail = max(abs(luminance(center) - luminance(avg)), peak shr 1)
        val index = bucket * FILTER_SIZE + min(15, detail shr 2) * 16 + min(15, grad / 6)
        val t = table[index].toInt() and 255
        return (center and -0x1000000) or ((r + ((dr*t + 128) shr 8)) shl 16) or
            ((g + ((dg*t + 128) shr 8)) shl 8) or (b + ((db*t + 128) shr 8))
    }
}
