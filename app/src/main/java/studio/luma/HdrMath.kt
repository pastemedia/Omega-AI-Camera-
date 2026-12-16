package studio.luma

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Gain is measured on gamma-encoded JPEG luminance, not in linear sensor EV.
// Compare quantiles to tolerate small shifts and ignore clipped areas.
internal fun hdrExposure(base: List<NightPatch>, extra: List<NightPatch>): HdrExposure? {
    fun quantiles(patches: List<NightPatch>): IntArray {
        val histogram = IntArray(256)
        for (patch in patches) for (v in patch.fine) histogram[v]++
        val total = histogram.sum()
        var v = 0
        var sum = histogram[0]
        return IntArray(19) { i ->
            while (v < 255 && sum * 20 < total * (i + 1)) sum += histogram[++v]
            v
        }
    }
    val a = quantiles(base)
    val b = quantiles(extra)
    val ratios = a.indices.filter { min(a[it], b[it]) >= 12 && max(a[it], b[it]) <= 243 }
        .map { b[it].toDouble() / a[it] }.sorted()
    if (ratios.size < 3) return null
    val ratio = ratios[ratios.size / 2]
    val gain = max(ratio, 1 / ratio)
    if (gain !in 1.08..2.8) return null
    return HdrExposure(ratio < 1, gain)
}

internal class HdrExposure(val darkExtra: Boolean, gain: Double) {
    private val brighter = IntArray(256) { min(255, (it * gain).roundToInt()) }

    // Project the darker frame onto the brighter frame's range before estimating
    // translation. Mapping in this direction reproduces the clipping of highlights.
    fun align(base: List<NightPatch>, extra: List<NightPatch>): Shift? {
        val darker = if (darkExtra) extra else base
        val projected = darker.map { patch ->
            NightPatch(IntArray(patch.fine.size) { brighter[patch.fine[it]] * 0x10101 })
        }
        return if (darkExtra) estimateShift(base, projected) else estimateShift(projected, extra)
    }

    // A smooth ramp limits both the strength and rate of change of the blend.
    // Shadows only consume the brighter frame and highlights only the darker one.
    private val ramp = IntArray(256) { y ->
        val t = (if (darkExtra) (y - 148) / 107.0 else (116 - y) / 116.0).coerceIn(0.0, 1.0)
        ((if (darkExtra) 70 else 132) * t * t * (3 - 2 * t)).roundToInt()
    }

    fun blend(base: Int, extra: Int, edge: Int = 32): Int {
        var weight = ramp[luminance(base)]
        if (weight == 0 || edge <= 0) return base
        val dark = if (darkExtra) extra else base
        val light = if (darkExtra) base else extra
        val dr = dark ushr 16 and 255
        val dg = dark ushr 8 and 255
        val db = dark and 255
        val lr = light ushr 16 and 255
        val lg = light ushr 8 and 255
        val lb = light and 255
        // Reject moving subjects and incompatible colours. Taper the mask for
        // small residuals caused by JPEG noise and the camera's own tone curve.
        val error = max(abs(brighter[dr] - lr), max(abs(brighter[dg] - lg), abs(brighter[db] - lb)))
        if (error >= 44 || luminance(light) <= luminance(dark)) return base
        if (error > 16) weight = weight * (44 - error) / 28
        if (edge < 32) weight = weight * edge / 32
        val w = if (darkExtra) 256 - weight else weight
        return 0xff000000.toInt() or
            ((dr + (((lr - dr) * w + 128) shr 8)) shl 16) or
            ((dg + (((lg - dg) * w + 128) shr 8)) shl 8) or
            (db + (((lb - db) * w + 128) shr 8))
    }
}
