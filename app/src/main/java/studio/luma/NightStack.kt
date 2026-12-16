package studio.luma

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import java.io.File
import kotlin.math.abs
import kotlin.math.min

// Keep only one additional full-size bitmap in memory. The reference patches
// remain fixed as we blend each aligned frame into the working image.
internal fun stackNight(
    photo: Bitmap, extras: List<File>,
    source: (File) -> ImageDecoder.Source = { ImageDecoder.createSource(it) }
): Int {
    val w = photo.width
    val h = photo.height
    if (extras.isEmpty() || min(w, h) < NightPatch.SIDE || !photo.isMutable) return 0
    val reference = framePatches(photo)
    val bands = FrameBands(photo)
    var merged = 0
    for (file in extras.take(2)) {
        val bitmap = try {
            ImageDecoder.decodeBitmap(source(file)) { decoder, info, _ ->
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
            val shift = estimateShift(reference, framePatches(bitmap)) ?: continue
            val weight = 256 / (merged + 2)
            if (bands.blend(bitmap, shift) { base, input, _ -> combineNightPixel(base, input, weight) })
                merged++
        } catch (_: OutOfMemoryError) {
            break
        } finally {
            bitmap.recycle()
        }
    }
    return merged
}
