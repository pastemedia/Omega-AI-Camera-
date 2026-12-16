package studio.luma

import kotlin.math.*

enum class PhotoStyle(val title: String) {
    NATURAL("Natural"), VIVID("Vivid"), CINEMA("Cinema"),
    PORTRAIT("Portrait"), FILM("Film"), MOODY("Moody")
}

private fun smooth(value: Float): Float {
    val x = value.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/** Render a packed sRGB pixel. All scene and recipe work happens once per photo. */
class StyleRenderer(
    style: PhotoStyle,
    samples: IntArray,
    strength: Float,
    recipe: FloatArray? = null,
    width: Int = 0,
    height: Int = 0
) {
    private val amount = if (strength.isFinite()) strength.coerceIn(0f, 1f) else 0f
    private val curve = FloatArray(256)
    private val red = FloatArray(256)
    private val green = FloatArray(256)
    private val blue = FloatArray(256)
    private val saturation: Float
    private val vibrance: Float
    private val grain = style == PhotoStyle.FILM
    private val horizontal = if (width > 1) 2f / (width - 1) else 0f
    private val vertical = if (height > 1) 2f / (height - 1) else 0f
    private val vignette: Float

    init {
        // Values are in physical recipe units, including signed hue sine/cosine pairs.
        val data = recipe?.takeIf { it.size == 21 && it.all { value -> value.isFinite() } }
            ?: adaptiveRecipe(style, samples)
        val gain = 2f.pow(data[0].coerceIn(-2f,2f) * .62f)
        val warmth = data[1].coerceIn(-1f,1f) * 44f
        val tint = data[2].coerceIn(-1f,1f) * 35f
        val shadows = data[3].coerceIn(-1f,1f) * .25f
        val highlights = data[4].coerceIn(-1f,1f) * .22f
        val contrast = data[5].coerceIn(-1f,1f) * .35f
        val fade = data[15].coerceIn(0f,1f)
        saturation = data[13].coerceIn(-1f,1f) * .75f
        vibrance = data[14].coerceIn(-1f,1f) * .78f
        vignette = if (width > 1 && height > 1) data[16].coerceIn(0f,1f) * .44f else 0f

        // Reject inverted tone knots. Limit the displacement, including the end points,
        // so an extreme suggestion cannot erase all detail in a tonal range.
        val knots = FloatArray(5) { i ->
            val original = i * .25f
            data[i+6].coerceIn(original - .11f, original + .11f).coerceIn(0f,1f)
        }
        fun tintVector(index: Int, weight: Int): FloatArray {
            val angle = atan2(data[index], data[index+1])
            val rgb = FloatArray(3) { cos(angle - it * (2f * PI.toFloat() / 3f)) }
            val mean = .30f*rgb[0] + .59f*rgb[1] + .11f*rgb[2]
            return FloatArray(3) { (rgb[it] - mean) * data[weight].coerceIn(0f,.3f) * 100f }
        }
        val low = tintVector(17,11)
        val high = tintVector(19,12)
        for (i in curve.indices) {
            val x = i / 255f
            // Smooth exposure roll-off, then independent low and high tone adjustments.
            val base = x * gain / (1f + x * (gain - 1f))
            val t = base + 4f * base * (1f-base) * (
                shadows*(1f-base) + highlights*base + contrast*(base-.5f))
            val p = t.coerceIn(0f,1f)
            val k = (4f*p).toInt().coerceAtMost(3)
            val mapped = knots[k] + (knots[k+1] - knots[k]) * (4f*p-k)
            val graded = p + (mapped-p)*.38f + fade*.10f*(1f-p)*(1f-p)
            val level = (graded * 255f).coerceIn(0f,255f)
            curve[i] = if (i == 0) level else max(curve[i-1], level)

            val mask = 4f * x * (1f - x)
            val weight = smooth((x-.18f)/.64f)
            fun split(channel: Int) = low[channel] + (high[channel] - low[channel]) * weight
            red[i] = mask * (warmth + tint*.45f + split(0))
            green[i] = mask * (-.3f*warmth - tint*.31f + split(1))
            blue[i] = mask * (-warmth + tint*.45f + split(2))
        }
    }

    fun render(pixel: Int, x: Int, y: Int): Int {
        if (amount == 0f) return pixel
        val r = pixel shr 16 and 255
        val g = pixel shr 8 and 255
        val b = pixel and 255
        val l = luminance(pixel)
        val spread = maxOf(r,g,b) - minOf(r,g,b)
        // Ease colour changes across warm skin-like hues, including darker tones.
        val skin = smooth((r-g)/18f) * smooth((g-b+7)/15f) * (1f - smooth((spread-90)/80f))
        val protection = 1f - .72f*skin
        val chroma = 1f + protection * (saturation + vibrance * (1f-smooth(spread/165f)))
        var target = curve[l] + (l - curve[l]) * .30f * skin
        if (vignette > 0f) {
            val dx = x * horizontal - 1f
            val dy = y * vertical - 1f
            val radius = (dx*dx + dy*dy) * .5f
            target *= 1f - vignette * radius * radius * protection
        }
        if (grain) {
            // Deterministic monochrome grain, attenuated in skin and near clipping.
            var hash = 73856093 * x xor (19349663 * y)
            hash = (hash xor (hash ushr 16)) * 0x45d9f3b
            val noise = (((hash xor (hash ushr 16)) and 255) - 127.5f) / 42f
            target += noise * protection * (l*(255-l) / 16256f)
        }
        target = target.coerceIn(0f,255f)
        val dr = (r-l)*chroma + red[l]*protection
        val dg = (g-l)*chroma + green[l]*protection
        val db = (b-l)*chroma + blue[l]*protection
        // Reduce chroma as a unit at the gamut boundary to keep saturated hues stable.
        val highest = maxOf(dr,dg,db)
        val lowest = minOf(dr,dg,db)
        var scale = 1f
        if (target+highest > 255f) scale = (255f-target) / highest
        if (target+lowest < 0f) scale = min(scale, -target/lowest)
        fun channel(c: Int, deviation: Float) =
            (c + amount*(target + scale*deviation - c) + .5f).toInt().coerceIn(0,255)
        return (pixel and 0xff000000.toInt()) or (channel(r,dr) shl 16) or
            (channel(g,dg) shl 8) or channel(b,db)
    }
}

/** Build a local recipe from scene statistics when the model is absent or unavailable. */
private fun adaptiveRecipe(style: PhotoStyle, samples: IntArray): FloatArray {
    val histogram = IntArray(256)
    var spread = 0L
    var neutral = 0
    var warmth = 0L
    var tint = 0L
    for (pixel in samples) {
        val l = luminance(pixel)
        val r = pixel shr 16 and 255
        val g = pixel shr 8 and 255
        val b = pixel and 255
        histogram[l]++
        val range = maxOf(r,g,b) - minOf(r,g,b)
        spread += range
        if (l in 48..220 && range < 24) {
            warmth += r-b
            tint += 2*g-r-b
            neutral++
        }
    }
    fun quantile(p: Float): Int {
        var remaining = (samples.size * p).toInt()
        for (i in histogram.indices) {
            remaining -= histogram[i]
            if (remaining < 0) return i
        }
        return (p * 255f).toInt()
    }
    val low = quantile(.10f)
    val mid = quantile(.50f)
    val high = quantile(.90f)
    val ev = ((118-mid)/260f).coerceIn(-.16f,.31f)
    val shadow = ((48-low)/190f).coerceIn(-.04f,.23f)
    val highlight = ((215-high)/200f).coerceIn(-.16f,.045f)
    val contrast = ((177-high+low)/700f).coerceIn(-.06f,.09f)
    val colour = (spread.toFloat()/max(1,samples.size)/95f).coerceIn(0f,1f)
    val neutralCount = max(neutral, max(1, samples.size/8))
    val temperature = -warmth.toFloat()/neutralCount/320f
    val correction = tint.toFloat()/neutralCount/600f
    val a = floatArrayOf(ev,temperature,correction,shadow,highlight,contrast,
        0f,.25f,.50f,.75f,1f,0f,0f,0f,.065f*(1f-colour),0f,0f,
        -.5f,-.866f,.58f,.815f)
    when (style) {
        PhotoStyle.NATURAL -> Unit
        PhotoStyle.VIVID -> {
            a[5]+=.20f; a[13]=.16f-.08f*colour; a[14]+=.24f; a[16]=.12f
        }
        PhotoStyle.CINEMA -> {
            a[0]-=.065f; a[4]-=.13f; a[5]+=.14f
            a[11]=.16f; a[12]=.12f; a[13]=-.08f; a[15]=.15f; a[16]=.26f
        }
        PhotoStyle.PORTRAIT -> {
            a[0]+=.09f; a[1]+=.07f; a[3]+=.11f; a[4]-=.12f
            a[5]-=.06f; a[13]=-.055f; a[16]=.12f
        }
        PhotoStyle.FILM -> {
            a[1]+=.12f; a[4]-=.14f; a[5]+=.10f; a[11]=.085f
            a[13]=-.10f; a[15]=.46f; a[16]=.21f
        }
        PhotoStyle.MOODY -> {
            a[0]-=.32f; a[1]-=.10f; a[3]-=.10f; a[4]-=.12f; a[5]+=.22f
            a[11]=.13f; a[13]=-.19f; a[16]=.38f
        }
    }
    return a
}
