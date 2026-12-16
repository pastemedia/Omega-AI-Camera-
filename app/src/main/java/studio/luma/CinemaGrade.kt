package studio.luma

import android.content.Context
import java.nio.ByteBuffer
import kotlin.math.*

/**
 * A causal model for colour and exposure changes. Each stream owns its own history.
 * Readbacks contain only the ungraded 32 × 18 input. The display and encoder share
 * one uniform so neither the creative grade nor the correction feeds back into it.
 */
internal class CinemaGrade private constructor(private val model: DenseModel) {
    companion object {
        const val FILE = "luma_cinema_v1.bin"
        private const val N = 32 * 18
        private val ranks = intArrayOf(10, 30, 50, 70, 90)
        private val scales = floatArrayOf(.22f,.105f,.075f,.16f)
        private val limits = floatArrayOf(.24f,.11f,.075f,.14f)
        private val dead = floatArrayOf(.016f,.009f,.007f,.021f)

        fun load(context: Context): CinemaGrade? = try {
            decode(context.assets.open(FILE).use { it.readBytes() })
        } catch (_: Exception) { null }

        fun decode(bytes: ByteArray) = CinemaGrade(
            DenseModel.decode(bytes, 0x4c563031, intArrayOf(48,32,16,4)) // LV01
        )

        // Encoded SDR RGB. Endpoint-preserving correction, a soft toe and shoulder,
        // restrained colour in highlights and split toning reduced on warm hues.
        const val GLSL = """
            vec3 cinema(vec3 rgb, vec4 grade) {
                vec3 shift = vec3(grade.x + grade.y - 0.5*grade.z,
                                  grade.x + grade.z, grade.x - grade.y - 0.5*grade.z);
                vec3 c = rgb + rgb*(1.0-rgb)*(shift + grade.w*(2.0*rgb-1.0));
                float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
                float tone = 0.018 + 0.958*y + 0.50*y*(1.0-y)*(2.0*y-1.0);
                float warm = smoothstep(0.0,0.09,c.r-c.b)*smoothstep(-0.03,0.04,c.g-c.b);
                float sat = 0.96 + 0.04*warm - 0.20*smoothstep(0.68,1.0,y);
                vec3 split = mix(vec3(-0.020,0.007,0.018), vec3(0.017,0.003,-0.017),
                                 smoothstep(0.20,0.80,y));
                vec3 result = vec3(tone) + (c-y)*sat + split*(1.0-0.8*warm)*(4.0*y*(1.0-y));
                return clamp(result,0.0,1.0);
            }
        """
    }

    fun fresh() = CinemaGrade(model)

    private val history = FloatArray(28)
    private val recent = FloatArray(4)
    private val speed = FloatArray(4)
    private val previous = IntArray(N * 4)
    private val hist = Array(4) { IntArray(256) }
    private val from = FloatArray(4)
    private val target = FloatArray(4)
    private val current = FloatArray(4)
    private var last = -1L
    private var settling = 0

    // Let the camera settle for four samples after a deliberate exposure,
    // focus or zoom change. Measure future drift relative to the new framing.
    fun reframe() {
        settling = 4
    }

    fun sample(rgba: ByteBuffer, timestampNs: Long) {
        require(rgba.remaining() == N*4)
        val offset = rgba.position()
        val delta = timestampNs - last
        val stats = FloatArray(28)
        val x = FloatArray(48)
        for (h in hist) h.fill(0)
        for (p in 0 until N*4 step 4) {
            val r = rgba.get(offset+p).toInt() and 255
            val g = rgba.get(offset+p+1).toInt() and 255
            val b = rgba.get(offset+p+2).toInt() and 255
            for (j in 0..3) {
                val v = when (j) {
                    0 -> (77*r + 150*g + 29*b) shr 8
                    1 -> r
                    2 -> g
                    else -> b
                }
                hist[j][v]++
                x[36+j] += abs(v-previous[p+j]).toFloat()
                previous[p+j] = v
            }
        }
        for (j in 0..3) {
            val h = hist[j]
            val k = j*7
            var sum = 0
            var weight = 0
            for (v in h.indices) {
                sum += h[v]*v
                weight += h[v]*v*(255-v)
            }
            stats[k] = sum.toFloat()/N
            stats[k+1] = weight.toFloat()/(255*N)
            x[28+2*j] = stats[k]
            x[29+2*j] = stats[k+1]
            x[36+j] /= N.toFloat()
            var v = 0
            var seen = h[0]
            for (i in ranks.indices) {
                while (seen <= ranks[i]*N/100) seen += h[++v]
                stats[k+2+i] = v.toFloat()
            }
        }
        // A cut, camera restart or stale preview must not transfer a cast to a new scene.
        val trends = floatArrayOf(stats[7], stats[14], stats[21], stats[6]-stats[2])
        val cut = last < 0L || delta !in 1..700_000_000L || (x[37]+x[38]+x[39]) > 174f
        if (cut || settling > 0) {
            stats.copyInto(history)
            speed.fill(0f)
            if (cut) from.fill(0f) else params(timestampNs).copyInto(from)
            target.fill(0f)
            if (settling > 0) settling--
        } else {
            val alpha = 1f - exp(-delta / 1_300_000_000f)
            for (i in stats.indices) {
                x[i] = stats[i] - history[i]
                history[i] += alpha*x[i]
            }
            for (i in trends.indices) {
                x[44+i] = speed[i]
                speed[i] = trends[i]-recent[i]
                x[40+i] = speed[i]
            }
            params(timestampNs).copyInto(from)
            // Cancel the model's static bias. Mirror the signed changes while
            // keeping motion magnitude and the current light level constant.
            val out = model.predict(x)
            for (i in x.indices) if (i !in 28..39) x[i] = -x[i]
            val reverse = model.predict(x)
            for (i in out.indices) {
                val v = (out[i]-reverse[i])*(.5f*scales[i])
                target[i] = if (v.isFinite()) sign(v)*(abs(v)-dead[i]).coerceIn(0f,limits[i]) else 0f
            }
        }
        trends.copyInto(recent)
        last = timestampNs
    }

    /** Interpolate on the camera timebase, independent of encoder cadence. */
    fun params(timestampNs: Long): FloatArray {
        val t = ((timestampNs-last)/100_000_000f).coerceIn(0f,1f)
        for (i in current.indices) current[i] = from[i] + (target[i]-from[i])*t
        return current
    }
}
