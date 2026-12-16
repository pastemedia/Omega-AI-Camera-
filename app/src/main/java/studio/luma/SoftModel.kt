package studio.luma

import android.content.Context
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp

/** Common recipe for a still or a film frame. Sigma is measured in 8-bit RGB levels. */
internal data class SoftLight(val lift: Float, val sigma: Float, val strength: Float)

/** Predict from native-resolution texture and scene light, before any Luma colour adjustments. */
internal class SoftModel private constructor(private val network: DenseModel) {
    companion object {
        const val FILE = "luma_soft_v1.bin"
        private const val COUNT = 32*18
        private val ranks = intArrayOf(5,15,30,50,70,85,95)
        private val bins = intArrayOf(0,1,2,4,7,11,16,23)
        fun load(context: Context): SoftModel? = try {
            decode(context.assets.open(FILE).use { it.readBytes() })
        } catch (_: Exception) { null }

        fun decode(bytes: ByteArray) = SoftModel(
            DenseModel.decode(bytes,0x4c533031,intArrayOf(32,32,16,3)) // LS01
        )
    }

    // Each RGB sample uses the fourth byte to describe its *original* neighbours.
    // Looking at differences across the sparse grid itself would mistake structure for noise.
    private fun features(rgba: ByteBuffer): FloatArray {
        require(rgba.remaining() == COUNT*4)
        val light = IntArray(256)
        val detail = IntArray(32)
        val gradient = IntArray(8)
        val x = FloatArray(32)
        val offset = rgba.position()
        for (i in offset until offset + COUNT*4 step 4) {
            val r = rgba.get(i).toInt() and 255
            val g = rgba.get(i+1).toInt() and 255
            val b = rgba.get(i+2).toInt() and 255
            val packed = rgba.get(i+3).toInt() and 255
            val d = packed and 31
            val edge = packed ushr 5
            val y = (77*r+150*g+29*b) shr 8
            val peak = maxOf(r,g,b)
            light[y]++
            detail[d]++
            gradient[edge]++
            x[7] += y.toFloat()
            if (y < 48) x[8]++
            if (y > 220) x[9]++
            if (peak >= 250) x[10]++
            x[11] += (peak-minOf(r,g,b)).toFloat()
            x[27] += d.toFloat()
            x[28] += edge.toFloat()
            if (d>2 && edge<=1) x[29]++
            if (d>5 && edge<=3) x[30]++
            if (d>8 && edge>=6) x[31]++
        }
        var y = 0
        var seen = light[0]
        for (i in ranks.indices) {
            while (seen <= ranks[i]*COUNT/100) seen += light[++y]
            x[i] = y.toFloat()
        }
        for (i in 1..31) detail[i] += detail[i-1]
        for (i in bins.indices) x[12+i] = detail[bins[i]].toFloat()
        var sum = 0
        for (i in 0..6) {
            sum += gradient[i]
            x[20+i] = sum.toFloat()
        }
        for (i in 7..31) x[i] /= COUNT.toFloat()
        return x
    }

    fun predict(rgba: ByteBuffer): SoftLight = estimate(rgba).first

    fun estimate(rgba: ByteBuffer): Pair<SoftLight, Float> {
        val x = features(rgba)
        val out = network.predict(x)
        val mean = x[7]
        if (out.any { !it.isFinite() }) return SoftLight(0f,0f,0f) to mean
        val room = ((191f-mean)/78f).coerceIn(0f,1f)
        val dark = ((mean-3f)/35f).coerceIn(0f,1f)
        val ceiling = .49f*room*dark*(1f-.60f*(x[10]*2).coerceIn(0f,1f))
        val sigma = (out[1]*16f).coerceIn(0f,22f)
        val floor = (.09f+.24f*((sigma-2f)/8f).coerceIn(0f,1f))*room*dark
        val lift = minOf(maxOf(out[0]*.40f,floor),ceiling)
        val ramp = ((sigma-1.35f)/2.4f).coerceIn(0f,1f)*((.98f-x[12])/.30f).coerceIn(0f,1f)
        return SoftLight(lift,sigma,(out[2]*.75f).coerceIn(0f,.82f)*ramp) to mean
    }
}

/** Smooth the three controls, never the moving frames. Owned by one renderer thread. */
internal class SoftVideo(private val model: SoftModel) {
    private val from = FloatArray(3)
    private val target = FloatArray(3)
    private val output = FloatArray(3)
    private var last = -1L
    private var previousMean = 0f
    private var hold = 0

    fun reframe() {
        // A gesture is deliberate. Let AE settle before adapting brightness again.
        hold = 4
    }

    fun sample(rgba: ByteBuffer, timestampNs: Long) {
        val (recipe, mean) = model.estimate(rgba)
        val dt = timestampNs-last
        val reset = last < 0 || dt !in 1..700_000_000L || (hold == 0 && abs(mean-previousMean)>48f)
        val next = floatArrayOf(recipe.lift,recipe.sigma,recipe.strength)
        if (reset) {
            next.copyInto(from)
            next.copyInto(target)
        } else {
            params(timestampNs).copyInto(from)
            for (i in target.indices) {
                if (i == 0 && hold > 0) continue
                val tau = if (i == 0) 700_000_000f else 440_000_000f
                target[i] += (1f-exp(-dt/tau))*(next[i]-target[i])
            }
        }
        if (hold > 0) hold--
        previousMean = mean
        last = timestampNs
    }

    fun params(timestampNs: Long): FloatArray {
        val t = ((timestampNs-last)/100_000_000f).coerceIn(0f,1f)
        for (i in output.indices) output[i] = from[i]+(target[i]-from[i])*t
        return output
    }
}
