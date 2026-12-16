package studio.luma

import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class BracketModelTest {
    private fun asset(): ByteArray {
        val path = "src/main/assets/${BracketModel.FILE}"
        return File(path).takeIf { it.exists() }?.readBytes() ?: File("app/$path").readBytes()
    }

    private val model = BracketModel.decode(asset())

    private fun preview(value: (Int) -> Int) =
        IntArray(72 * 96) { -0x1000000 or (value(it % 256) * 0x010101) }

    @Test fun matchesPythonOnShadowHighlightAndMixedHistograms() {
        // Frozen parity_ev outputs of training/skills/bracket.py.
        val examples = listOf(
            preview { it } to BracketSpacing(2f, 1f),
            preview { it / 2 } to BracketSpacing(.67f, 1.67f),
            preview { 128 + it / 2 } to BracketSpacing(2f, .67f),
            preview { it * it / 255 } to BracketSpacing(2f, 1f),
            preview { 255 - it * it / 255 } to BracketSpacing(2f, .67f),
            preview { if (it < 64) 255 else it / 3 } to BracketSpacing(2f, 2f),
            preview { if (it < 64) 24 else it } to BracketSpacing(1.67f, 1.67f)
        )
        for ((pixels, expected) in examples) {
            assertEquals(expected, model.predict(pixels))
            assertEquals(expected, model.predict(pixels.reversedArray()))
        }
    }

    @Test fun weakOrMissingSignalsRequestFallback() {
        assertNull(model.predict(intArrayOf()))
        assertNull(model.predict(IntArray(200) { it * 0x010101 }))
        assertNull(model.predict(preview { 72 }))
        assertNull(model.predict(preview { if (it < 128) 0 else 255 }))
        assertNull(model.predict(preview { if (it < 4) 255 else 30 + it % 20 }))
    }

    @Test fun rejectsTruncatedDamagedOrNonFiniteWeights() {
        val bytes = asset()
        assertThrows(IllegalArgumentException::class.java) { BracketModel.decode(bytes.copyOf(16)) }
        bytes[17] = (bytes[17].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { BracketModel.decode(bytes) }
        ByteBuffer.wrap(bytes).putFloat(4, Float.NaN)
        val end = bytes.size - 32
        MessageDigest.getInstance("SHA-256").digest(bytes.copyOf(end)).copyInto(bytes, end)
        assertThrows(IllegalArgumentException::class.java) { BracketModel.decode(bytes) }
    }
}
