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
    // Keep coarse scores to distinguish a real displacement from chance
    // fits in dark noise, repeated patterns or two unrelated low-contrast frames.
    val radius = NightPatch.MARGIN / NightPatch.SCALE
    val diameter = 2 * radius + 1
    val scores = IntArray(diameter * diameter)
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
            if (coarse) scores[(dy + radius) * diameter + dx + radius] = score
            if (score < lowest || (score == lowest && dx * dx + dy * dy < best.dx * best.dx + best.dy * best.dy)) {
                best = Shift(dx, dy)
                lowest = score
            }
        }
        return best
    }

    val rough = best(-radius..radius, -radius..radius, true)
    val typical = scores.average()
    val minimum = scores.min()
    // Coarse offsets one cell apart can be the same motion, rounded in
    // different directions. A distant near-tie suggests repeated texture.
    val ambiguity = (typical - minimum) * .025
    for (i in scores.indices) {
        if (scores[i] - minimum >= ambiguity) continue
        if (abs(i % diameter - radius - rough.dx) > 1 || abs(i / diameter - radius - rough.dy) > 1)
            return null
    }
    fun around(d: Int) = max(-radius, d - 1) * NightPatch.SCALE..min(radius, d + 1) * NightPatch.SCALE
    val fine = best(around(rough.dx), around(rough.dy), false)
    // Recheck the final neighbourhood on a denser grid. At high ISO the
    // sparse search can favour a one-pixel error purely by chance.
    fun dense(dx: Int, dy: Int): Int {
        val offset = dy * NightPatch.SIDE + dx
        var sum = 0
        for (k in base.indices) {
            val a = base[k].fine
            val b = extra[k].fine
            for (y in NightPatch.MARGIN until NightPatch.SIDE - NightPatch.MARGIN) {
                val start = y * NightPatch.SIDE + NightPatch.MARGIN
                for (i in start until start + 64) sum += min(abs(a[i] - b[i + offset]), 32)
            }
        }
        return sum
    }
    fun adjacent(d: Int) = max(-NightPatch.MARGIN, d - 1)..min(NightPatch.MARGIN, d + 1)
    var result = fine
    var aligned = dense(fine.dx, fine.dy)
    if (aligned > 4 * 16 * samples) {
        for (dy in adjacent(fine.dy)) for (dx in adjacent(fine.dx)) {
            if (dx == fine.dx && dy == fine.dy) continue
            val score = dense(dx, dy)
            if (score < aligned) {
                aligned = score
                result = Shift(dx, dy)
            }
        }
    }
    if (aligned > 15 * 16 * samples) return null
    // Require the match to improve on typical candidate offsets by 14%
    // on at least one scale. Constant exposures need no spatial correction.
    if (minimum >= typical * .86 && aligned >= typical * 16 * .86) {
        return if (scores.all { it == minimum } && aligned == minimum * 16) Shift(0, 0) else null
    }
    if (result.dx == 0 && result.dy == 0) return result
    return if (dense(0, 0) <= aligned + samples * 4) Shift(0, 0) else result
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
