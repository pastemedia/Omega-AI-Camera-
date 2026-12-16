package studio.luma

import android.content.Context
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.exp
import kotlin.math.ln

/** Suggest an EV-slider direction. This model never changes camera settings. */
internal class MeterModel private constructor(
    private val threshold: Double,
    private val weights: Array<DoubleArray>
) {
    companion object {
        internal const val FILE = "luma_meter_v1.bin"
        private const val FEATURES = 12 // 7 percentiles, mean, geometric mean, tails, bias
        private const val PAYLOAD = 8 + 3 * FEATURES * 4
        private val ranks = intArrayOf(2, 10, 25, 50, 75, 90, 98)
        private val logY = DoubleArray(256) { ln(it.coerceAtLeast(4) / 255.0) }

        fun load(context: Context): MeterModel? = try {
            decode(context.assets.open(FILE).use { it.readBytes() })
        } catch (_: Exception) {
            null // Optional advice should never prevent preview or capture.
        }

        internal fun decode(bytes: ByteArray): MeterModel {
            require(bytes.size == PAYLOAD + 32)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(bytes, 0, PAYLOAD)
            require(MessageDigest.isEqual(digest.digest(), bytes.copyOfRange(PAYLOAD, bytes.size)))
            val input = ByteBuffer.wrap(bytes)
            require(input.int == 0x4c4d4531) // LME1
            val threshold = input.float.toDouble()
            require(threshold in .5..1.0)
            val weights = Array(3) {
                DoubleArray(FEATURES) { input.float.toDouble().also { require(it.isFinite()) } }
            }
            return MeterModel(threshold, weights)
        }
    }

    /** Accept packed RGB/ARGB or a byte-valued grayscale vector. -1 lower, 0 hold, +1 lift. */
    fun predict(pixels: IntArray): Int {
        val n = pixels.size
        if (n < 256) return 0
        val gray = pixels.all { it in 0..255 }
        val hist = IntArray(256)
        for (pixel in pixels) hist[if (gray) pixel else luminance(pixel)]++

        val x = DoubleArray(FEATURES)
        var seen = 0
        var rank = 0
        for (y in hist.indices) {
            val count = hist[y]
            if (count == 0) continue
            seen += count
            while (rank < ranks.size && seen * 100L > (n-1L) * ranks[rank]) {
                x[rank++] = y / 255.0
            }
            x[7] += count * y.toDouble()
            x[8] += count * logY[y]
            if (y <= 16) x[9] += count.toDouble()
            if (y >= 245) x[10] += count.toDouble()
        }
        x[7] /= n * 255.0
        x[8] = exp(x[8] / n)
        x[9] /= n.toDouble()
        x[10] /= n.toDouble()
        x[11] = 1.0
        if ((x[6]-x[0]) * 255 < 20 - 1e-8) return 0

        val scores = DoubleArray(3)
        for (i in weights.indices) {
            for (j in x.indices) scores[i] += weights[i][j] * x[j]
        }
        val best = if (scores[2] > scores[0]) 2 else 0
        val confidence = 1.0 / scores.sumOf { exp(it - scores[best]) }
        if (confidence < threshold) return 0
        // Protect competing highlights or shadows, like the training gates.
        return when {
            best == 2 && x[3] <= 90/255.0 && x[10] <= .02 && x[9] < .60 -> 1
            best == 0 && x[3] >= 150/255.0 && x[9] <= .04 && x[5] >= 210/255.0 -> -1
            else -> 0
        }
    }
}
