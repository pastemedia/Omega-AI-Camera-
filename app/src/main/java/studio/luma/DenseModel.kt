package studio.luma

import java.nio.ByteBuffer
import java.security.MessageDigest

/** A checksummed, standardized regression network shared by the photo and video models. */
internal class DenseModel private constructor(
    private val mean: FloatArray, private val scale: FloatArray, private val layers: List<Layer>
) {
    companion object {
        fun decode(bytes: ByteArray, magic: Int, sizes: IntArray): DenseModel {
            val count = 2*sizes[0] + sizes.asList().zipWithNext().sumOf { (i,o) -> (i+1)*o }
            val length = 4 + 4*count
            require(bytes.size == length + 32)
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update(bytes,0,length)
            require(MessageDigest.isEqual(hash.digest(),bytes.copyOfRange(length,bytes.size)))
            val input = ByteBuffer.wrap(bytes)
            require(input.int == magic)
            fun read(n: Int) = FloatArray(n) { input.float.also { require(it.isFinite()) } }
            val mean = read(sizes[0])
            val scale = read(sizes[0])
            require(scale.all { it > 0f })
            return DenseModel(mean, scale, sizes.asList().zipWithNext().map { (i,o) ->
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

    fun predict(x: FloatArray): FloatArray {
        var output = FloatArray(mean.size) { ((x[it]-mean[it])/scale[it]).coerceIn(-4f,4f) }
        for ((i, layer) in layers.withIndex()) output = layer.evaluate(output,i != layers.lastIndex)
        return output
    }
}
