package studio.luma

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private fun hdrPatches(image: Bitmap): List<NightPatch> {
    val side = NightPatch.SIDE
    val rgb = IntArray(side * side)
    return List(16) { i ->
        val x = (image.width - side) * (2 * (i % 4) + 1) / 8
        val y = (image.height - side) * (2 * (i / 4) + 1) / 8
        image.getPixels(rgb, 0, side, x, y, side, side)
        NightPatch(rgb)
    }
}

// Process one bracket at a time against the untouched primary alignment data.
// The caller keeps the original JPEG. Only the mutable working copy is modified.
internal fun fuseHdr(
    photo: Bitmap, extras: List<File>,
    source: (File) -> ImageDecoder.Source = { ImageDecoder.createSource(it) }
): Int {
    val w = photo.width
    val h = photo.height
    if (extras.isEmpty() || min(w, h) < NightPatch.SIDE || !photo.isMutable) return 0
    val reference = hdrPatches(photo)
    val base = IntArray(w)
    val input = IntArray(w)
    val used = mutableSetOf<Boolean>()
    for (file in extras.take(2)) {
        val bitmap = try {
            ImageDecoder.decodeBitmap(source(file)) { decoder, info, _ ->
                val size = info.size
                require(abs(size.width.toDouble() * h / (size.height.toDouble() * w) - 1) < .005)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setTargetSize(w, h)
            }
        } catch (e: Exception) {
            android.util.Log.w("Luma","Skipping HDR exposure",e)
            continue
        } catch (_: OutOfMemoryError) {
            break
        }
        try {
            val sample = hdrPatches(bitmap)
            val exposure = hdrExposure(reference, sample) ?: continue
            if (exposure.darkExtra in used) continue
            val (dx, dy) = exposure.align(reference, sample) ?: continue
            val start = max(0, -dx)
            val count = w - abs(dx)
            val top = max(0, -dy)
            val end = min(h, h - dy)
            var changed = false
            for (y in top until end) {
                photo.getPixels(base, 0, count, start, y, count, 1)
                bitmap.getPixels(input, 0, count, start + dx, y + dy, count, 1)
                val vertical = min(y - top, end - 1 - y)
                for (i in 0 until count) {
                    val edge = min(vertical, min(i, count - 1 - i))
                    val result = exposure.blend(base[i], input[i], edge)
                    if (result != base[i]) changed = true
                    base[i] = result
                }
                photo.setPixels(base, 0, count, start, y, count, 1)
            }
            if (changed) used.add(exposure.darkExtra)
        } catch (_: OutOfMemoryError) {
            break
        } finally {
            bitmap.recycle()
        }
    }
    return used.size
}
