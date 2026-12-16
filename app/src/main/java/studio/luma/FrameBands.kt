package studio.luma

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Amortize Android's JNI bitmap calls without making another full-size image.
// The two buffers total at most 512 KiB for typical photos.
internal fun bandHeight(width: Int): Int = (65_536 / width).coerceIn(1, 32)

/** Blend only the intersecting pixels of two aligned frames. */
internal class FrameBands(private val photo: Bitmap) {
    private val rows = bandHeight(photo.width)
    private val base = IntArray(photo.width * rows)
    private val input = IntArray(base.size)

    inline fun blend(extra: Bitmap, shift: Shift, update: (Int, Int, Int) -> Int): Boolean {
        val (dx, dy) = shift
        val start = max(0, -dx)
        val count = photo.width - abs(dx)
        val top = max(0, -dy)
        val end = min(photo.height, photo.height - dy)
        var changed = false
        for (y in top until end step rows) {
            val n = min(rows, end - y)
            photo.getPixels(base, 0, count, start, y, count, n)
            extra.getPixels(input, 0, count, start + dx, y + dy, count, n)
            var dirty = false
            var i = 0
            for (row in y until y + n) {
                val vertical = min(row - top, end - 1 - row)
                for (x in 0 until count) {
                    val result = update(base[i], input[i], min(vertical, min(x, count - 1 - x)))
                    if (result != base[i]) {
                        base[i] = result
                        dirty = true
                    }
                    i++
                }
            }
            if (dirty) {
                photo.setPixels(base, 0, count, start, y, count, n)
                changed = true
            }
        }
        return changed
    }
}

internal fun framePatches(image: Bitmap): List<NightPatch> {
    val side = NightPatch.SIDE
    val rgb = IntArray(side * side)
    return List(16) { i ->
        val x = (image.width - side) * (2 * (i % 4) + 1) / 8
        val y = (image.height - side) * (2 * (i / 4) + 1) / 8
        image.getPixels(rgb, 0, side, x, y, side, side)
        NightPatch(rgb)
    }
}

// Pointwise operators such as RAW development and looks need no neighbouring rows.
internal inline fun Bitmap.transformBands(render: (Int, Int, Int) -> Int) {
    val w = width
    val h = height
    val rows = bandHeight(w)
    val pixels = IntArray(w * rows)
    for (top in 0 until h step rows) {
        val n = min(rows, h - top)
        getPixels(pixels, 0, w, 0, top, w, n)
        var i = 0
        for (y in top until top + n) for (x in 0 until w) {
            pixels[i] = render(pixels[i], x, y)
            i++
        }
        setPixels(pixels, 0, w, 0, top, w, n)
    }
}
