package studio.luma

import android.content.Context
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.*

/** An image-level 40 → 32 → 16 → 4 network, trained in training/skills/balance.py. */
internal class BalanceModel private constructor(
    private val mean: FloatArray, private val scale: FloatArray, private val layers: List<Layer>
) {
    companion object {
        const val FILE = "luma_balance_v1.bin"
        private val ranks = intArrayOf(2, 10, 25, 50, 75, 90, 98)
        private val sizes = intArrayOf(40, 32, 16, 4)

        fun load(context: Context): BalanceModel? = try {
            decode(context.assets.open(FILE).use { it.readBytes() })
        } catch (_: Exception) { null }

        fun decode(bytes: ByteArray): BalanceModel {
            val count = 2*sizes[0] + sizes.asList().zipWithNext().sumOf { (i,o) -> (i+1)*o }
            val length = 4 + 4*count
            require(bytes.size == length + 32)
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update(bytes,0,length)
            require(MessageDigest.isEqual(hash.digest(),bytes.copyOfRange(length,bytes.size)))
            val input = ByteBuffer.wrap(bytes)
            require(input.int == 0x4c423031) // LB01
            fun read(n: Int) = FloatArray(n) { input.float.also { require(it.isFinite()) } }
            val mean = read(sizes[0])
            val scale = read(sizes[0])
            require(scale.all { it > 0f })
            return BalanceModel(mean, scale, sizes.asList().zipWithNext().map { (i,o) ->
                Layer(read(i*o),read(o))
            })
        }
    }

    private class Layer(val weights: FloatArray, val bias: FloatArray) {
        fun evaluate(x: FloatArray, relu: Boolean): FloatArray {
            val out = bias.copyOf()
            var index = 0
            for (v in x) for (j in out.indices) out[j] += v * weights[index++]
            if (relu) for (j in out.indices) out[j] = out[j].coerceAtLeast(0f)
            return out
        }
    }

    private fun features(pixels: IntArray): FloatArray {
        val n = pixels.size
        val hist = Array(4) { IntArray(256) }
        val groups = IntArray(9)
        var spread = 0L
        var dark = 0
        var light = 0
        for (c in pixels) {
            val y = luminance(c)
            val r = c ushr 16 and 255
            val g = c ushr 8 and 255
            val b = c and 255
            hist[0][y]++
            hist[1][r]++
            hist[2][g]++
            hist[3][b]++
            if (y <= 12) dark++
            if (y >= 243) light++
            val chroma = maxOf(r,g,b)-minOf(r,g,b)
            spread += chroma
            fun add(k: Int) {
                groups[k]++
                groups[k+1] += r-b
                groups[k+2] += 2*g-r-b
            }
            if (y in 48..212) add(0)
            if (y in 164..240) add(3)
            if (y in 35..234 && chroma <= 58) add(6)
        }
        val result = FloatArray(40)
        var i = 0
        for (h in hist) {
            var value = 0
            var seen = h[0]
            for (rank in ranks) {
                while (value < 255 && seen <= rank*n/100) seen += h[++value]
                result[i++] = value.toFloat()
            }
        }
        result[i++] = dark*255f/n
        result[i++] = light*255f/n
        result[i++] = spread.toFloat()/n
        for (k in 0..6 step 3) {
            val divisor = maxOf(groups[k], n/16, 1).toFloat()
            result[i++] = groups[k]*255f/n
            result[i++] = groups[k+1]/divisor
            result[i++] = groups[k+2]/divisor
        }
        return result
    }

    fun predict(pixels: IntArray): Balance {
        if (pixels.size !in 64..1_000_000) return Balance()
        val x = features(pixels)
        val range = x[6]-x[0]
        if (range < 25f) return Balance()
        val narrow = range < 135f && x[3] in 60f..190f
        var output = FloatArray(40) { ((x[it]-mean[it])/scale[it]).coerceIn(-4f,4f) }
        for ((i, layer) in layers.withIndex()) output = layer.evaluate(output,i != layers.lastIndex)
        if (output.any { !it.isFinite() }) return Balance()
        fun limit(index: Int, scale: Float, threshold: Float, maximum: Float): Float {
            val raw = output[index]*scale
            return sign(raw)*(abs(raw)-threshold).coerceIn(0f,maximum)
        }
        return Balance(limit(0,.65f,.14f,if (narrow) .18f else .4f),limit(1,.32f,.07f,.2f),
            limit(2,.21f,.052f,.14f),limit(3,.22f,.043f,.16f))
    }
}

internal data class Balance(
    val light: Float = 0f, val warmth: Float = 0f, val tint: Float = 0f, val contrast: Float = 0f
) {
    fun describe(): String = buildList {
        if (light != 0f) add(if (light > 0) "lighter midtones" else "darker midtones")
        if (warmth != 0f) add(if (warmth > 0) "warmer colour" else "cooler colour")
        if (tint != 0f) add(if (tint > 0) "less magenta" else "less green")
        if (contrast != 0f) add(if (contrast > 0) "stronger contrast" else "softer contrast")
    }.joinToString()
}

/** Endpoint-preserving channel curves, generated once per strength setting. */
internal class BalancePass(balance: Balance, strength: Float) {
    private val table = Array(3) { channel ->
        val bias = balance.light + when (channel) {
            0 -> balance.warmth - .5 * balance.tint
            1 -> balance.tint.toDouble()
            else -> -balance.warmth - .5 * balance.tint
        }
        val amount = if (strength.isFinite()) strength.coerceIn(0f,1f) else 0f
        IntArray(256) { i ->
            if (i == 0 || i == 255 || amount == 0f) i else {
                val logit = ln(i/(255.0-i)) * (1.0+balance.contrast) + bias
                val target = 255.0/(1.0+exp(-logit))
                (i + amount*(target-i)).roundToInt().coerceIn(0,255)
            }
        }
    }
    val changed = table.any { c -> c.indices.any { c[it] != it } }
    fun render(pixel: Int) = (pixel and -0x1000000) or
        (table[0][pixel ushr 16 and 255] shl 16) or (table[1][pixel ushr 8 and 255] shl 8) or
        table[2][pixel and 255]
}
