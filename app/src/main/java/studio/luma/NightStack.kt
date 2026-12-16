package studio.luma

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private fun patches(image: Bitmap): List<NightPatch> {
    val side = NightPatch.SIDE
    val rgb = IntArray(side * side)
    return List(16) { i ->
        val x = (image.width - side) * (2 * (i % 4) + 1) / 8
        val y = (image.height - side) * (2 * (i / 4) + 1) / 8
        image.getPixels(rgb, 0, side, x, y, side, side)
        NightPatch(rgb)
    }
}

// Keep only one additional full-size bitmap in memory. The reference patches
// remain fixed as we blend each aligned frame into the working image.
internal fun stackNight(photo: Bitmap, extras: List<File>): Int {
    val w = photo.width
    val h = photo.height
    if (extras.isEmpty() || min(w, h) < NightPatch.SIDE || !photo.isMutable) return 0
    val reference = patches(photo)
    val base = IntArray(w)
    val input = IntArray(w)
    var merged = 0
    for (file in extras.take(2)) {
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val size = info.size
                // Allow rounding from scaling the primary, never stretch a rotated or cropped image.
                require(abs(size.width.toDouble() * h / (size.height.toDouble() * w) - 1) < .005)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setTargetSize(w, h)
            }
        } catch (_: Exception) {
            continue
        } catch (_: OutOfMemoryError) {
            break
        }
        try {
            val (dx, dy) = estimateShift(reference, patches(bitmap)) ?: continue
            val weight = 256 / (merged + 2)
            val start = max(0, -dx)
            val count = w - abs(dx)
            for (y in max(0, -dy) until min(h, h - dy)) {
                photo.getPixels(base, 0, count, start, y, count, 1)
                bitmap.getPixels(input, 0, count, start + dx, y + dy, count, 1)
                for (i in 0 until count) base[i] = combineNightPixel(base[i], input[i], weight)
                photo.setPixels(base, 0, count, start, y, count, 1)
            }
            merged++
        } finally {
            bitmap.recycle()
        }
    }
    return merged
}
