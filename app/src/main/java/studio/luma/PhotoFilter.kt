package studio.luma

import kotlin.math.abs
import kotlin.math.roundToInt

enum class PhotoFilter(val title: String) {
    NONE("None"), AUTO("Auto"), WARM("Warm"), COOL("Cool"), CHROME("Chrome"),
    FADE("Fade"), MONO("Mono"), NOIR("Noir"), SEPIA("Sepia")
}

/**
 * A deterministic grade on packed sRGB. Compute the curves once per image.
 * The graph resolves Auto from the scene before constructing this renderer.
 */
internal class FilterRenderer(private val filter: PhotoFilter, strength: Float) {
    private val mix = when {
        filter == PhotoFilter.NONE || filter == PhotoFilter.AUTO || !strength.isFinite() -> 0
        else -> (256f * strength.coerceIn(0f, 1f)).roundToInt()
    }

    private val curve = IntArray(if (mix == 0) 0 else 256) { i ->
        val x = i / 255f
        // The bell goes to zero at black and white. Its signed counterpart
        // increases midtone contrast without clipping the ends of the ramp.
        val bell = 4f * x * (1f - x)
        val contrast = 255f * x * (1f - x) * (2f * x - 1f)
        when (filter) {
            PhotoFilter.WARM -> rgb(i + 11f * bell, i + 2f * bell, i - 11f * bell)
            PhotoFilter.COOL -> rgb(i - 11f * bell, i + bell, i + 11f * bell)
            PhotoFilter.CHROME -> gray(i + .32f * contrast)
            PhotoFilter.FADE -> rgb(16f + 233f * x, 18f + 228f * x, 23f + 219f * x)
            PhotoFilter.MONO -> gray(i + .12f * contrast)
            PhotoFilter.NOIR -> gray(i + .75f * contrast - 12f * bell)
            PhotoFilter.SEPIA -> rgb(i + 26f * bell, i + 4f * bell, i - 29f * bell)
            else -> i * 0x010101
        }
    }

    private fun gray(value: Float) = value.roundToInt().coerceIn(0, 255) * 0x010101
    private fun rgb(r: Float, g: Float, b: Float) =
        (r.roundToInt().coerceIn(0, 255) shl 16) or
            (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)

    private fun channels(r: Int, g: Int, b: Int) =
        (curve[r] and 0xff0000) or (curve[g] and 0xff00) or (curve[b] and 0xff)

    private fun chrome(r: Int, g: Int, b: Int): Int {
        val red = curve[r] and 255
        val green = curve[g] and 255
        val blue = curve[b] and 255
        val y = (77 * red + 150 * green + 29 * blue + 128) shr 8
        // One shared saturation boost keeps the hue stable. Limit the gain to
        // the available headroom so no channel can cross the gamut boundary.
        val room = minOf(minOf(red, green, blue), 255 - maxOf(red, green, blue))
        val boost = minOf(48, room)
        val rr = red + (((red - y) * boost + 128) shr 8)
        val gg = green + (((green - y) * boost + 128) shr 8)
        val bb = blue + (((blue - y) * boost + 128) shr 8)
        return (rr shl 16) or (gg shl 8) or bb
    }

    fun render(pixel: Int): Int {
        if (mix == 0) return pixel
        val r = pixel ushr 16 and 255
        val g = pixel ushr 8 and 255
        val b = pixel and 255
        val grade = when (filter) {
            PhotoFilter.WARM, PhotoFilter.COOL -> channels(r, g, b)
            PhotoFilter.CHROME -> chrome(r, g, b)
            PhotoFilter.FADE -> {
                val y = luminance(pixel)
                channels((4 * r + y + 2) / 5, (4 * g + y + 2) / 5, (4 * b + y + 2) / 5)
            }
            PhotoFilter.MONO, PhotoFilter.SEPIA -> curve[luminance(pixel)]
            // A red-sensitive monochrome mix separates warm subjects from blue skies.
            PhotoFilter.NOIR -> curve[(102 * r + 138 * g + 16 * b + 128) shr 8]
            else -> return pixel
        }
        val alpha = pixel and -0x1000000
        if (mix == 256) return alpha or grade
        // The weights sum to 256, so rounded channels fit in separate 16-bit lanes.
        val inv = 256 - mix
        val rb = (pixel and 0xff00ff) * inv + (grade and 0xff00ff) * mix + 0x800080
        val green = (pixel and 0xff00) * inv + (grade and 0xff00) * mix + 0x8000
        return alpha or ((rb ushr 8) and 0xff00ff) or ((green ushr 8) and 0xff00)
    }
}

/**
 * Look for a consistent temperature bias in low-chroma midtones. Don't infer
 * a cast from saturated subjects, clipped highlights or green/magenta tints.
 * Tone-only decisions use percentiles to ignore a handful of outlier pixels.
 */
internal fun recommendFilter(samples: IntArray, face: Boolean): PhotoFilter {
    val n = samples.size
    if (n < 16) return PhotoFilter.NONE
    val histogram = IntArray(256)
    var neutral = 0
    var warm = 0
    var cool = 0
    var spreadSum = 0L
    for (pixel in samples) {
        val y = luminance(pixel)
        histogram[y]++
        val r = pixel ushr 16 and 255
        val g = pixel ushr 8 and 255
        val b = pixel and 255
        val spread = maxOf(r, g, b) - minOf(r, g, b)
        spreadSum += spread
        // Prefer brighter near-neutrals around faces to avoid mistaking a
        // natural skin tone for a scene-wide warm cast.
        if (y !in 44..226 || (face && y < 166) || spread > 48 || abs(2 * g - r - b) > 16) continue
        neutral++
        val threshold = if (face) 23 else 15
        if (r - b >= threshold) warm++
        if (b - r >= threshold) cool++
    }
    if (neutral * 4L >= n) {
        if (cool * 4L >= neutral * 3L) return PhotoFilter.WARM
        if (warm * 4L >= neutral * 3L) return PhotoFilter.COOL
    }
    if (face) return PhotoFilter.NONE

    var low = 0
    var high = 255
    var tail = n / 10
    while (tail >= histogram[low]) tail -= histogram[low++]
    tail = n / 10
    while (tail >= histogram[high]) tail -= histogram[high--]
    return when {
        low <= 38 && high >= 229 -> PhotoFilter.FADE
        low >= 32 && high <= 222 && high - low in 38..124 && spreadSum <= n * 58L -> PhotoFilter.CHROME
        else -> PhotoFilter.NONE
    }
}

internal fun filterRationale(filter: PhotoFilter, face: Boolean): String = when (filter) {
    PhotoFilter.NONE -> if (face) "Kept the original colours to protect skin tones."
        else "No clear benefit from a filter was detected."
    PhotoFilter.WARM -> if (face) "Bright neutral areas in the portrait looked cool."
        else "Neutral areas showed a blue cast."
    PhotoFilter.COOL -> if (face) "Bright neutral areas in the portrait looked warm."
        else "Neutral areas showed a warm cast."
    PhotoFilter.CHROME -> "Muted colours and low contrast called for a little more definition."
    PhotoFilter.FADE -> "Bright highlights and deep shadows called for softer contrast."
    PhotoFilter.MONO -> "A gentle black and white treatment."
    PhotoFilter.NOIR -> "Deep shadows and strong black and white contrast."
    PhotoFilter.SEPIA -> "Warm brown tones replace the original colours."
    PhotoFilter.AUTO -> "Use the scene to choose a filter."
}
