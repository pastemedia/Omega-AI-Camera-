package studio.luma

import kotlin.math.*

enum class Mode(val title: String) { NIGHT("Night"), AUTO("Photo"), PORTRAIT("Portrait"), PRO("Pro") }

fun luminance(c: Int) = ((c shr 16 and 255)*77 + (c shr 8 and 255)*150 + (c and 255)*29) shr 8

class Scene(pixels: IntArray, last: IntArray? = null) {
    val bins = IntArray(48)
    val average: Int
    val moving: Boolean
    val contrast: Boolean
    init {
        var total = 0L
        var change = 0L
        pixels.forEachIndexed { i, c ->
            val y = luminance(c)
            bins[y * bins.size / 256]++
            total += y
            if (last?.size == pixels.size) change += abs(y - luminance(last[i]))
        }
        average = (total / pixels.size).toInt()
        moving = change > 22L * pixels.size
        contrast = bins.last() > pixels.size / 30 && bins.take(7).sum() > pixels.size / 5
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
    private val softness = if (night) .58f else .26f
    fun render(rgb: Int, neighbours: Int, background: Int, alpha: Float): Int {
        val y = luminance(rgb)
        val detail = y - luminance(neighbours)
        val amount = when {
            abs(detail) < 9 -> -softness
            abs(detail) < 52 -> .13f
            else -> 0f
        }
        // Tone-map the background using its own blurred luminance. Applying
        // the original pixel's shift to both layers leaks sharp detail through.
        val shift = if (alpha >= 1f) (curve[y] - y).toFloat() else {
            val bg = luminance(background)
            (curve[y] - y) * alpha + (curve[bg] - bg) * (1f - alpha)
        }
        var out = 0xff000000.toInt()
        var s = 0
        while (s <= 16) {
            val c = rgb shr s and 255
            val n = neighbours shr s and 255
            val b = background shr s and 255
            val v = if (abs(c-n) < 60) c + amount*(c-n) else c.toFloat()
            out = out or ((b + alpha*(v-b) + shift).roundToInt().coerceIn(0,255) shl s)
            s += 8
        }
        return out
    }
}

fun average4(a: Int,b: Int,c: Int,d: Int): Int {
    fun pair(x: Int,y: Int) = (x and y) + (((x xor y) and 0xfefefe) ushr 1)
    return pair(pair(a,b),pair(c,d))
}
