package studio.luma

import android.content.Context
import android.util.Log
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.sqrt

/** Positive offsets in EV, to be subtracted from / added to the metered exposure. */
internal data class BracketSpacing(val darker: Float, val brighter: Float)

/**
 * Predict the relative utility of each exposure choice. The caller still decides
 * whether to bracket and enforces camera limits. No frames are stored.
 */
internal class BracketModel private constructor(
    private val first: FloatArray, private val bias: FloatArray,
    private val output: FloatArray, private val intercept: FloatArray
) {
    companion object {
        internal const val FILE = "luma_bracket_v1.bin"
        private const val HIDDEN = 24
        private val edges = intArrayOf(0, 16, 24, 32, 40, 48, 64, 80, 96, 112, 128, 144, 160, 176, 192, 208, 224, 236, 248, 253, 256)
        private val choices = floatArrayOf(.67f, 1f, 1.33f, 1.67f, 2f)

        fun load(context: Context): BracketModel? = try {
            decode(context.assets.open(FILE).use { it.readBytes() })
        } catch (e: Exception) {
            Log.w("Luma", "Using fixed HDR spacing", e)
            null
        }

        internal fun decode(bytes: ByteArray): BracketModel {
            val inputs = edges.size - 1
            val outputs = (choices.size - 1) * 2
            val size = 4 + 4 * (HIDDEN * (inputs + 1) + outputs * (HIDDEN + 1))
            require(bytes.size == size + 32)
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update(bytes, 0, size)
            require(MessageDigest.isEqual(hash.digest(), bytes.copyOfRange(size, bytes.size)))
            val data = ByteBuffer.wrap(bytes)
            require(data.int == 0x4c425231) // LBR1, big-endian, training/skills/bracket.py
            fun weights(n: Int) = FloatArray(n) { data.float.also { require(it.isFinite()) } }
            return BracketModel(weights(inputs * HIDDEN), weights(HIDDEN),
                weights(outputs * HIDDEN), weights(outputs))
        }
    }

    fun predict(pixels: IntArray): BracketSpacing? {
        if (pixels.size < 256) return null
        val hist = IntArray(256)
        for (pixel in pixels) hist[luminance(pixel)]++
        for (i in 1..255) hist[i] += hist[i - 1]
        // Match the 5th and 95th order statistics used during evaluation.
        val low = hist.indexOfFirst { it > pixels.size / 20 }
        val high = hist.indexOfFirst { it > pixels.size * 19 / 20 }
        if (high - low < 32 || (hist[247] - hist[15]) * 50 < pixels.size) return null
        val features = FloatArray(edges.size - 1) { i ->
            val below = if (i == 0) 0 else hist[edges[i] - 1]
            sqrt((hist[edges[i + 1] - 1] - below).toFloat() / pixels.size)
        }
        val hidden = FloatArray(HIDDEN) { unit ->
            var sum = bias[unit]
            for (i in features.indices) sum += first[unit * features.size + i] * features[i]
            sum.coerceAtLeast(0f)
        }
        fun best(side: Int): Float {
            // Output scores are differences from the smallest spacing.
            var bestScore = 0f
            var spacing = choices[0]
            for (i in 1 until choices.size) {
                val unit = side * (choices.size - 1) + i - 1
                var score = intercept[unit]
                for (j in hidden.indices) score += output[unit * HIDDEN + j] * hidden[j]
                if (score > bestScore) {
                    bestScore = score
                    spacing = choices[i]
                }
            }
            return spacing
        }
        return BracketSpacing(best(0), best(1))
    }
}
