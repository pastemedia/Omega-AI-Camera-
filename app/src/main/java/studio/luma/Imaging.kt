package studio.luma

import kotlin.math.*

enum class Mode(val title: String) { NIGHT("Night"), VIDEO("Video"), AUTO("Photo"), PORTRAIT("Portrait"), PRO("Pro") }

fun luminance(c: Int) = ((c shr 16 and 255)*77 + (c shr 8 and 255)*150 + (c and 255)*29) shr 8

class Scene(pixels: IntArray, last: IntArray? = null) {
    val bins = IntArray(48)
    val average: Int
    val moving: Boolean
    val contrast: Boolean
    init {
        val stats = sceneStats(pixels, last?.takeIf { it.size == pixels.size }, bins)
        average = stats.average
        moving = stats.moving
        contrast = stats.contrast
    }
    fun hint(mode: Mode) = when {
        moving && (average < 100 || mode == Mode.NIGHT) -> "Hold steady"
        average < 58 && mode == Mode.AUTO -> "Try Night mode"
        contrast -> "High contrast"
        else -> ""
    }
}

// Mild shadow lift with fixed black and white points. Apply the same delta
// to all channels to avoid introducing a colour cast.
class Tone(mean: Int, night: Boolean) {
    private val lift = ((118 - mean) * (if (night) .48 else .29)).coerceIn(-10.0, if (night) 42.0 else 23.0)
    val curve = IntArray(256) { y -> (y + lift * 4 * y * (255-y) / 65025).roundToInt() }
    fun render(rgb: Int, background: Int, alpha: Float): Int {
        val y = luminance(rgb)
        if (alpha >= 1f) {
            val delta = curve[y] - y
            if (delta == 0) return rgb or -0x1000000
            val r = ((rgb shr 16 and 255) + delta).coerceIn(0,255)
            val g = ((rgb shr 8 and 255) + delta).coerceIn(0,255)
            val b = ((rgb and 255) + delta).coerceIn(0,255)
            return -0x1000000 or (r shl 16) or (g shl 8) or b
        }
        // Tone-map the background using its own blurred luminance. Applying
        // the original pixel's shift to both layers leaks sharp detail through.
        val bg = luminance(background)
        val shift = (curve[y] - y) * alpha + (curve[bg] - bg) * (1f - alpha)
        var out = 0xff000000.toInt()
        var s = 0
        while (s <= 16) {
            val c = rgb shr s and 255
            val b = background shr s and 255
            out = out or ((b + alpha*(c-b) + shift).roundToInt().coerceIn(0,255) shl s)
            s += 8
        }
        return out
    }
}

// Round once after summing four samples. Keep packed channels independent
// and leave enough bits between them for carries. Matches training/train.py.
fun average4(a: Int, b: Int, c: Int, d: Int): Int {
    val mask = 0x00ff00ff
    val rb = (a and mask) + (b and mask) + (c and mask) + (d and mask) + 0x20002
    val ag = (a ushr 8 and mask) + (b ushr 8 and mask) + (c ushr 8 and mask) +
        (d ushr 8 and mask) + 0x20002
    return (rb ushr 2 and mask) or ((ag ushr 2 and mask) shl 8)
}
