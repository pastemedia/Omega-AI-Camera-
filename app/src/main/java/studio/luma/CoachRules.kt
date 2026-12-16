package studio.luma

import kotlin.math.abs

internal data class FaceBox(val left: Float, val top: Float, val right: Float, val bottom: Float)

internal data class CoachTip(val text: String, val x: Float? = null, val y: Float? = null)

// Target coordinates are fractions of the preview. Keep centered compositions
// and subjects already near a third undisturbed.
internal fun framingTip(pixels: IntArray, face: FaceBox?): CoachTip? {
    val third = 1f / 3
    if (face != null) {
        if (face.right <= face.left || face.bottom <= face.top) return null
        val x = (face.left + face.right) / 2
        val y = (face.top + face.bottom) / 2
        return when {
            face.left < .025f || face.right > .975f || face.bottom > .975f ->
                CoachTip("Leave space around the face")
            face.top < .035f -> CoachTip("Leave room above the head")
            face.top > .34f -> CoachTip("Place the face higher in the frame", x, third)
            x < .21f || x > .79f ->
                CoachTip("Try framing the face on a third", if (x < .5f) third else 1 - third, y)
            else -> null
        }
    }

    // Use local edges only when they cluster in one small area. A broad
    // horizon, flat wall or repeated texture gives no reliable subject cue.
    val width = 72
    val height = 96
    if (pixels.size != width * height) return null
    var weight = 0f
    var sx = 0f
    var sy = 0f
    var squared = 0f
    for (y in 1 until height - 1) for (x in 1 until width - 1) {
        val i = y * width + x
        val dx = abs(luminance(pixels[i + 1]) - luminance(pixels[i - 1]))
        val dy = abs(luminance(pixels[i + width]) - luminance(pixels[i - width]))
        val w = (dx + dy - 45).coerceIn(0, 120).toFloat()
        if (w == 0f) continue
        val u = (x + .5f) / width
        val v = (y + .5f) / height
        weight += w
        sx += w * u
        sy += w * v
        squared += w * (u * u + v * v)
    }
    if (weight < 4200f) return null
    val x = sx / weight
    val y = sy / weight
    val spread = squared / weight - x * x - y * y
    if (spread > .025f || x in 0.20f..0.80f && y in 0.20f..0.80f) return null
    return CoachTip("Try placing the subject on a third",
        if (x < .5f) third else 1 - third, if (y < .5f) third else 1 - third)
}

internal class SteadyFrame {
    private var previous: CoachTip? = null
    private var samples = 0

    fun reset() {
        previous = null
        samples = 0
    }

    // Two consecutive samples suppress transient composition hints. A large
    // movement or uninformative frame immediately clears any old advice.
    fun update(pixels: IntArray, scene: Scene, face: FaceBox?): CoachTip? {
        if (scene.moving || scene.average !in 45..226 || pixels.size != 72 * 96) {
            reset()
            return null
        }
        val tip = framingTip(pixels, face)
        samples = if (previous?.text == tip?.text) (samples + 1).coerceAtMost(2) else 1
        previous = tip
        return tip.takeIf { samples == 2 }
    }

    val steady get() = samples == 2
}

internal fun chooseCoachTip(steady: Boolean, framing: CoachTip?, level: Float): CoachTip? {
    if (!steady) return null
    if (framing != null) return framing
    return if (abs(level) in 5f..17f) CoachTip("Level the phone") else null
}
