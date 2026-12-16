package studio.luma

import kotlin.math.abs
import kotlin.math.roundToInt

enum class HdrMode(val title: String) { AUTO("Auto"), ON("On"), OFF("Off") }

// Return only additional exposures. The user's base EV is always captured first.
internal fun exposureOptions(
    base: Int, step: Float, limits: IntRange, spacing: BracketSpacing? = null
): List<Int> {
    if (!step.isFinite() || step <= 0 || base !in limits) return emptyList()
    fun span(ev: Float?): Int {
        val distance = ev?.takeIf { it.isFinite() && it in .67f..2f } ?: 1.33f
        return (distance / step).roundToInt().coerceAtLeast(1)
    }
    return listOf((base - span(spacing?.darker)).coerceIn(limits),
        (base + span(spacing?.brighter)).coerceIn(limits))
        .filter { abs(it - base) * step >= .4f }
}
