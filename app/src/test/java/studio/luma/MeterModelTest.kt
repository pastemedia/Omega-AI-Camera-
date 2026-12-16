package studio.luma

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MeterModelTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val model get() = checkNotNull(MeterModel.load(context))

    @Test fun matchesExportedPythonDirectionsAcrossBrightnessRamp() {
        // Expected values from meter.py's predict on these same grayscale ramps.
        val net = model
        val expected = listOf(1,1,1,0,0,0,0,0,0,-1,-1,-1)
        expected.forEachIndexed { level, direction ->
            val gray = IntArray(72*96) { it % 130 + 5 + 10*level }
            val packed = IntArray(gray.size) { gray[it] * 0x010101 }
            val argb = IntArray(gray.size) { packed[it] or 0xff000000.toInt() }
            assertEquals(direction, net.predict(gray))
            assertEquals(direction, net.predict(packed))
            assertEquals(direction, net.predict(argb))
        }
    }

    @Test fun withholdsAdviceForSmallFlatOrConflictingScenes() {
        val net = model
        assertEquals(0, net.predict(IntArray(255) { 20 + it%60 }))
        assertEquals(1, net.predict(IntArray(256) { 20 + it%60 }))
        assertEquals(0, net.predict(IntArray(1024) { 5 }))
        assertEquals(0, net.predict(IntArray(1024) { 254 }))
        val shadows = IntArray(1000) { 20 + it%60 }
        val highlights = IntArray(1000) { 170 + it%80 }
        assertEquals(1, net.predict(shadows))
        assertEquals(-1, net.predict(highlights))
        shadows.fill(255, 0, 30)
        highlights.fill(0, 0, 50)
        assertEquals(0, net.predict(shadows))
        assertEquals(0, net.predict(highlights))
    }

    @Test fun rgbUsesTheSameLumaAsTheRestOfTheCamera() {
        val net = model
        val colors = IntArray(1024) {
            ((35 + it%61) shl 16) or ((18 + it%55) shl 8) or (5 + it%32)
        }
        assertEquals(1, net.predict(colors))
        assertEquals(net.predict(IntArray(colors.size) { luminance(colors[it]) }), net.predict(colors))
    }

    @Test fun rejectsDamagedWeights() {
        val bytes = context.assets.open(MeterModel.FILE).use { it.readBytes() }
        assertEquals(184, bytes.size)
        assertThrows(IllegalArgumentException::class.java) { MeterModel.decode(bytes.copyOf(80)) }
        bytes[8] = (bytes[8].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { MeterModel.decode(bytes) }
    }
}
