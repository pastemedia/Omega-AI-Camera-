package studio.luma

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import java.io.File
import kotlin.math.abs
import kotlin.math.min

// Process one bracket at a time against the untouched primary alignment data.
// The caller keeps the original JPEG. Only the mutable working copy is modified.
internal fun fuseHdr(
    photo: Bitmap, extras: List<File>,
    source: (File) -> ImageDecoder.Source = { ImageDecoder.createSource(it) }
): Int {
    val w = photo.width
    val h = photo.height
    if (extras.isEmpty() || min(w, h) < NightPatch.SIDE || !photo.isMutable) return 0
    val reference = framePatches(photo)
    val bands = FrameBands(photo)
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
            val sample = framePatches(bitmap)
            val exposure = hdrExposure(reference, sample) ?: continue
            if (exposure.darkExtra in used) continue
            val shift = exposure.align(reference, sample) ?: continue
            if (bands.blend(bitmap, shift) { base, input, edge -> exposure.blend(base, input, edge) })
                used.add(exposure.darkExtra)
        } catch (_: OutOfMemoryError) {
            break
        } finally {
            bitmap.recycle()
        }
    }
    return used.size
}
