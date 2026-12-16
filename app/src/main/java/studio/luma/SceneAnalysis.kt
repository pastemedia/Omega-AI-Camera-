package studio.luma

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

internal data class SceneStats(val average: Int, val moving: Boolean, val contrast: Boolean)

// CameraX returns neutral black for points outside the sensor. Only trim matched
// bands on opposite sides so a dark foreground or bright sky remains visible.
private fun padding(pixels: IntArray, rows: Int, columns: Int, step: Int, stride: Int): Int {
    var n = 0
    while (n < rows / 3) {
        val start = n * step
        val end = (rows - 1 - n) * step
        for (column in 0 until columns) {
            val i = column * stride
            if (luminance(pixels[start + i]) > 6 || luminance(pixels[end + i]) > 6) return n
        }
        n++
    }
    return 0 // A nearly black frame is not evidence of padding.
}

internal fun sceneStats(pixels: IntArray, previous: IntArray?, bins: IntArray): SceneStats {
    if (pixels.isEmpty()) return SceneStats(0, false, false)
    // PreviewSampler supplies 72 × 96. Other callers include square image
    // thumbnails for tone mapping. Unknown layouts are treated as a strip.
    val preview = pixels.size == 72 * 96
    val side = sqrt(pixels.size.toDouble()).toInt()
    val w = when {
        preview -> 72
        side * side == pixels.size -> side
        else -> pixels.size
    }
    val h = pixels.size / w
    fun border(axis: Int, across: Int, step: Int, stride: Int): Int {
        if (!preview) return 0
        val current = padding(pixels, axis, across, step, stride)
        // Measure movement only inside the common field when the stream changes.
        return if (previous == null) current else
            max(current, padding(previous, axis, across, step, stride))
    }
    val left = border(w, h, 1, w)
    val top = border(h, w, w, 1)
    val width = w - 2 * left
    val height = h - 2 * top
    // Pool into approximately 4 × 4 blocks to reduce sensor noise, hot pixels
    // and isolated blown highlights without averaging away a moving subject.
    val cols = if (width < 16) width else width / 4
    val rows = if (height < 16) height else height / 4
    val blocks = IntArray(cols * rows)
    val old = if (previous != null) IntArray(blocks.size) else null
    var sum = 0L
    var shadows = 0
    var highlights = 0
    var clipped = 0
    for (by in 0 until rows) for (bx in 0 until cols) {
        val x0 = left + bx * width / cols
        val x1 = left + (bx + 1) * width / cols
        val y0 = top + by * height / rows
        val y1 = top + (by + 1) * height / rows
        var now = 0
        var before = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val i = y * w + x
            val luma = luminance(pixels[i])
            bins[luma * bins.size / 256]++
            now += luma
            if (previous != null) before += luminance(previous[i])
        }
        val k = by * cols + bx
        val area = (x1 - x0) * (y1 - y0)
        sum += now
        val value = now / area
        blocks[k] = value
        if (old != null) old[k] = before / area
        if (value <= 66) shadows++
        if (value >= 215) highlights++
        if (value >= 246) clipped++
    }
    val contrast = shadows * 100 >= blocks.size * 8 &&
        (highlights * 100 >= blocks.size * 7 || clipped * 100 >= blocks.size * 3)
    val moving = old != null && spatialChange(blocks, old, cols)
    return SceneStats((sum / (width * height)).toInt(), moving, contrast)
}

// Estimate one monotonic exposure change for the entire frame by matching
// luminance ranks. Ties use the median rather than an arbitrary spatial order.
// Compare the corrected levels at the original positions, so objects moving
// between frames still count even when the histogram is unchanged.
private fun spatialChange(now: IntArray, old: IntArray, cols: Int): Boolean {
    // Treat a complete blackout / whiteout as a cut rather than normal flicker.
    if (abs(now.average() - old.average()) > 160) return true
    // If a highlight or shadow was clipped, several tones collapsed into
    // one value. Match toward the more clipped frame to avoid treating the
    // return of detail as movement. A blank frame has no detail to match.
    val oldClipped = old.count { it == 0 || it == 255 }
    val nowClipped = now.count { it == 0 || it == 255 }
    // Otherwise match toward the wider range: if a small subject leaves an
    // even background, mapping everything to that one tone would hide it.
    val reverse = when {
        now.max() == now.min() -> true
        old.max() == old.min() -> false
        oldClipped != nowClipped -> oldClipped > nowClipped
        else -> now.max() - now.min() < old.max() - old.min()
    }
    val source = if (reverse) now else old
    val target = if (reverse) old else now
    val sorted = target.sortedArray()
    val frequencies = IntArray(256)
    for (level in source) frequencies[level]++
    val remap = IntArray(256)
    var rank = 0
    for (level in frequencies.indices) {
        val count = frequencies[level]
        if (count == 0) continue
        remap[level] = sorted[rank + count / 2]
        rank += count
    }
    var changed = 0
    val residual = IntArray(now.size)
    for (i in now.indices) {
        val delta = target[i] - remap[source[i]]
        residual[i] = delta
        if (abs(delta) >= 17) changed++
        if (abs(delta) < 32) continue
        // Two adjacent blocks changing strongly in the same direction detect
        // motion over less than 1% of the frame. Ignore isolated outliers.
        fun agrees(other: Int) = abs(other) >= 32 && delta * other > 0
        if ((i % cols > 0 && agrees(residual[i - 1])) ||
            (i >= cols && agrees(residual[i - cols]))) return true
    }
    return changed * 100 >= now.size * 12
}
