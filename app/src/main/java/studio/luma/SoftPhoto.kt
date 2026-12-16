package studio.luma

import android.content.Context
import android.graphics.Bitmap
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** A frozen Camera looks frame. Apply just the shared pass once, before slider edits. */
internal data class SoftPreview(val denoise: Boolean, val enhanced: Boolean) {
    fun prepare(context: Context, source: Bitmap): Bitmap {
        val model = SoftModel.load(context) ?: return source
        val image = checkNotNull(source.copy(Bitmap.Config.ARGB_8888, true))
        val input = CaptureInputs(Mode.AUTO, hdr = HdrMode.OFF, softLight = true, denoise = denoise)
        processPhoto(context, image, CapturePlan.evaluate(input).afterFusion(0), softModel = { model })
        return image
    }
}

/** Match the video readback. Measure native one-pixel differences before downsampling. */
internal fun softPhotoSamples(photo: Bitmap): ByteBuffer {
    val w = photo.width
    val h = photo.height
    val rows = IntArray(w * 3)
    val samples = ByteBuffer.allocate(32 * 18 * 4)
    for (j in 0 until 18) {
        val y = (2*j + 1)*h/36
        val top = maxOf(0, y-1)
        val bottom = min(h-1, y+1)
        photo.getPixels(rows, 0, w, 0, top, w, bottom-top+1)
        for (i in 0 until 32) {
            val x = (2*i + 1)*w/64
            val p = (y-top)*w+x
            val c = rows[p]
            val n = luminance(rows[x])
            val s = luminance(rows[(bottom-top)*w+x])
            val west = luminance(rows[if (x == 0) p else p-1])
            val east = luminance(rows[if (x == w-1) p else p+1])
            val detail = min(31, (abs(4*luminance(c)-n-s-west-east)+2)/4)
            val gradient = min(7, (abs(n-s)+abs(west-east))/8)
            samples.put((c ushr 16).toByte()).put((c ushr 8).toByte()).put(c.toByte())
                .put((detail + 32*gradient).toByte())
        }
    }
    samples.rewind()
    return samples
}

/**
 * Fold the model's parameters into two per-shot tables. Q16 neighbour weights
 * and 32 steps per code value keep sub-pixel precision until the tone curve.
 */
internal class SoftPhoto(light: SoftLight) {
    val smoothing = light.strength > 0f
    private val weights = IntArray(256) { d ->
        val t = d / (8.0 + 2.6*light.sigma)
        (16384.0 * light.strength / (1.0 + t*t*t*t)).roundToInt()
    }
    private val curve = IntArray(255*32+1) { v ->
        val c = v / (255.0*32)
        val value = c + c*(1-c)*(light.lift*(1.30-.65*c) + .12*(1-2*c))
        (255*value).roundToInt().coerceIn(0,255)
    }

    fun tone(pixel: Int) = (pixel and -0x1000000) or
        (curve[(pixel ushr 16 and 255)*32] shl 16) or
        (curve[(pixel ushr 8 and 255)*32] shl 8) or curve[(pixel and 255)*32]

    private fun weight(c: Int, p: Int): Int {
        val r = abs((c ushr 16 and 255) - (p ushr 16 and 255))
        val g = abs((c ushr 8 and 255) - (p ushr 8 and 255))
        val b = abs((c and 255) - (p and 255))
        return weights[maxOf(r,g,b)]
    }

    fun render(c: Int, n: Int, s: Int, w: Int, e: Int): Int {
        if (!smoothing) return tone(c)
        val wn = weight(c,n)
        val ws = weight(c,s)
        val ww = weight(c,w)
        val we = weight(c,e)
        val wc = 65536 - wn - ws - ww - we
        var result = c and -0x1000000
        for (shift in 0..16 step 8) {
            val value = (c ushr shift and 255)*wc + (n ushr shift and 255)*wn +
                (s ushr shift and 255)*ws + (w ushr shift and 255)*ww + (e ushr shift and 255)*we
            result = result or (curve[(value+1024) ushr 11] shl shift)
        }
        return result
    }

    // The background is already blurred. Grade it independently so detail from
    // the in-focus subject cannot leak into areas outside the portrait mask.
    fun composite(foreground: Int, background: Int, alpha: Int): Int {
        if (alpha == 255) return foreground
        val blurred = tone(background)
        if (alpha == 0) return blurred
        var result = -0x1000000
        for (shift in 0..16 step 8) {
            val a = foreground ushr shift and 255
            val b = blurred ushr shift and 255
            val value = (a*alpha + b*(255-alpha) + 127)/255
            result = result or (value shl shift)
        }
        return result
    }
}
