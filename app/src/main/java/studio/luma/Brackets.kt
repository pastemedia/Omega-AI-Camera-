package studio.luma

import kotlin.math.abs
import kotlin.math.roundToInt

enum class HdrMode(val title: String) { AUTO("Auto"), ON("On"), OFF("Off") }

// Return only additional exposures. The user's base EV is always captured first.
internal fun exposureOptions(base: Int, step: Float, limits: IntRange): List<Int> {
    if (!step.isFinite() || step <= 0 || base !in limits) return emptyList()
    val span = (1.33f / step).roundToInt().coerceAtLeast(1)
    return listOf((base - span).coerceIn(limits), (base + span).coerceIn(limits))
        .filter { abs(it - base) * step >= .4f }
}
