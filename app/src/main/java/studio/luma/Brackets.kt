package studio.luma

import kotlin.math.abs
import kotlin.math.roundToInt

enum class HdrMode(val title: String) { AUTO("Auto"), ON("On"), OFF("Off") }

// Return only additional exposures. The user's base EV is always captured first.
internal fun bracketIndices(
    base: Int, step: Float, limits: IntRange, policy: HdrMode,
    contrast: Boolean, moving: Boolean, flash: Boolean
): List<Int> {
    if (policy == HdrMode.OFF || flash || !step.isFinite() || step <= 0 || base !in limits)
        return emptyList()
    if (policy == HdrMode.AUTO && (!contrast || moving)) return emptyList()
    val span = (1.33f / step).roundToInt().coerceAtLeast(1)
    return listOf((base - span).coerceIn(limits), (base + span).coerceIn(limits))
        .filter { abs(it - base) * step >= .4f }
}
