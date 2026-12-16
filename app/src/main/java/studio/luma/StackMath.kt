package studio.luma

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Read the extra frame at (x + dx, y + dy) for each reference pixel at (x, y).
internal data class Shift(val dx: Int, val dy: Int)

internal class NightPatch(rgb: IntArray) {
    val fine = IntArray(SIDE * SIDE) { luminance(rgb[it]) }
    val coarse = IntArray(SMALL * SMALL) { i ->
        val offset = (i / SMALL * SIDE + i % SMALL) * SCALE
        var sum = 0
        for (y in 0 until SCALE) {
            val p = offset + y * SIDE
            sum += fine[p] + fine[p + 1] + fine[p + 2] + fine[p + 3]
        }
        (sum + 8) / 16
    }

    companion object {
        const val MARGIN = 48
        const val SIDE = 2 * MARGIN + 64
        const val SCALE = 4
        const val SMALL = SIDE / SCALE
    }
}

// The same 16 x 16 grid samples each patch at both scales. Cap outliers so
// a moving subject or bright passing light cannot dominate the fit.
internal fun estimateShift(base: List<NightPatch>, extra: List<NightPatch>): Shift? {
    require(base.isNotEmpty() && base.size == extra.size)
    val samples = base.size * 16 * 16
    val coarseGrid = IntArray(256) { i -> (12 + i / 16) * NightPatch.SMALL + 12 + i % 16 }
    // Interleave all four phases. Sampling just one phase can miss edges
    // between grid points, especially the edges of JPEG blocks.
    val fineGrid = IntArray(256) { i ->
        val x = i % 16
        val y = i / 16
        (NightPatch.MARGIN + y * 4 + x % 4) * NightPatch.SIDE +
            NightPatch.MARGIN + x * 4 + y % 4
    }
    fun cost(dx: Int, dy: Int, coarse: Boolean): Int {
        val side = if (coarse) NightPatch.SMALL else NightPatch.SIDE
        val grid = if (coarse) coarseGrid else fineGrid
        val offset = dy * side + dx
        var sum = 0
        for (k in base.indices) {
            val a = if (coarse) base[k].coarse else base[k].fine
            val b = if (coarse) extra[k].coarse else extra[k].fine
            for (i in grid) sum += min(abs(a[i] - b[i + offset]), 32)
        }
        return sum
    }

    fun best(xs: IntRange, ys: IntRange, coarse: Boolean): Shift {
        var best = Shift(0, 0)
        var lowest = Int.MAX_VALUE
        for (dy in ys) for (dx in xs) {
            val score = cost(dx, dy, coarse)
            if (score < lowest || (score == lowest && dx * dx + dy * dy < best.dx * best.dx + best.dy * best.dy)) {
                best = Shift(dx, dy)
                lowest = score
            }
        }
        return best
    }

    val radius = NightPatch.MARGIN / NightPatch.SCALE
    val rough = best(-radius..radius, -radius..radius, true)
    fun around(d: Int) = max(-radius, d - 1) * NightPatch.SCALE..min(radius, d + 1) * NightPatch.SCALE
    val fine = best(around(rough.dx), around(rough.dy), false)
    val aligned = cost(fine.dx, fine.dy, false)
    if (aligned > 15 * samples) return null
    // Prefer no shift when noise in a featureless region makes a move look
    // marginally better. Large exposure or scene changes fail the above gate.
    return if (cost(0, 0, false) <= aligned + samples / 4) Shift(0, 0) else fine
}

// Strong changes keep the reference pixel. Taper weights for intermediate
// differences to avoid a hard seam where objects move across the frame.
internal fun combineNightPixel(base: Int, extra: Int, weight: Int): Int {
    val r = base ushr 16 and 255
    val g = base ushr 8 and 255
    val b = base and 255
    val dr = (extra ushr 16 and 255) - r
    val dg = (extra ushr 8 and 255) - g
    val db = (extra and 255) - b
    val change = max(abs(dr), max(abs(dg), abs(db)))
    if (change >= 36) return base
    val w = if (change <= 12) weight else weight * (36 - change) / 24
    return 0xff000000.toInt() or
        ((r + ((dr * w + 128) shr 8)) shl 16) or
        ((g + ((dg * w + 128) shr 8)) shl 8) or
        (b + ((db * w + 128) shr 8))
}
