package studio.luma

import kotlin.math.roundToInt

internal class RawPair<T : Any> {
    var jpeg: T? = null
    var raw: T? = null
    val complete get() = raw != null && jpeg != null
    val empty get() = raw == null && jpeg == null
}

/** Adapt shadow and highlight strength to the lower and upper quartiles of the decoded image. */
internal class RawTone(samples: IntArray) {
    private val offset: IntArray
    init {
        require(samples.isNotEmpty())
        val levels = IntArray(samples.size) { luminance(samples[it]) }.apply { sort() }
        val shadows = ((68 - levels[levels.size / 4]) * 0.38).coerceIn(-10.0, 24.0)
        val highlights = ((192 - levels[levels.size * 3 / 4]) * 0.23).coerceIn(-14.0, 12.0)
        offset = IntArray(256) { y ->
            val x = y / 255.0
            (4 * x * (1 - x) * (shadows * (1 - x) + highlights * x)).roundToInt()
        }
    }

    fun render(pixel: Int): Int {
        val r = pixel shr 16 and 255
        val g = pixel shr 8 and 255
        val b = pixel and 255
        // Preserve channel differences and never clip saturated colours.
        val delta = offset[luminance(pixel)].coerceIn(-minOf(r,g,b), 255 - maxOf(r,g,b))
        return pixel + 0x010101 * delta
    }
}
