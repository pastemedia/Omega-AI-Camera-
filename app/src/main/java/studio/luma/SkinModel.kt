package studio.luma

import android.content.Context
import android.graphics.Bitmap
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Quantized local regression trained by training/skin/train.py. */
internal class SkinModel private constructor(private val weights: ByteArray) {
    companion object {
        const val ASSET = "luma_skin_v1.bin"
        private const val SIZE = 8 * 8 * 8 * 8

        fun load(context: Context): SkinModel? = try {
            context.assets.open(ASSET).use { decode(it.readBytes()) }
        } catch (_: Exception) {
            null
        }

        fun decode(bytes: ByteArray): SkinModel? {
            val payload = 4 + SIZE
            if (bytes.size != payload + 32 || !bytes.copyOfRange(0,4).contentEquals("LSK1".toByteArray()))
                return null
            val sha = MessageDigest.getInstance("SHA-256")
            sha.update(bytes, 0, payload)
            if (!MessageDigest.isEqual(sha.digest(), bytes.copyOfRange(payload, bytes.size))) return null
            val weights = bytes.copyOfRange(4, payload)
            if (weights.any { (it.toInt() and 255) > 128 }) return null
            return SkinModel(weights)
        }
    }

    // Three small patches estimate fine texture relative to directional
    // structure. Neither skin colour nor absolute brightness is a model input.
    fun texture(photo: Bitmap, ox: Float, oy: Float, dx: Float, dy: Float): Int? {
        val patch = IntArray(13*13)
        var laplacian = 0
        var gradient = 0
        for (side in -1..1) {
            val u = side * .58f
            val v = if (side == 0) -.63f else .49f
            val x = (ox + dx*u - dy*v).roundToInt() - 6
            val y = (oy + dy*u + dx*v).roundToInt() - 6
            if (x < 0 || y < 0 || x + 13 > photo.width || y + 13 > photo.height) return null
            photo.getPixels(patch, 0, 13, x, y, 13, 13)
            for (i in patch.indices) patch[i] = luminance(patch[i])
            for (j in 1..11) for (i in 1..11) {
                val p = j * 13 + i
                val n = patch[p - 13]
                val s = patch[p + 13]
                val e = patch[p + 1]
                val w = patch[p - 1]
                laplacian += min(48, abs(4 * patch[p] - n - s - e - w))
                gradient += min(48, abs(n - s) + abs(e - w))
            }
        }
        return (laplacian * 8 / gradient.coerceAtLeast(1) - 4).coerceIn(0,7)
    }

    fun gain(texture: Int, residual8: Int, span: Int, gradient: Int): Float {
        val index = (texture shl 9) or (min(7, abs(residual8) shr 3) shl 6) or
            (min(7, span shr 2) shl 3) or min(7, gradient shr 2)
        return (weights[index].toInt() and 255) / 256f
    }
}
