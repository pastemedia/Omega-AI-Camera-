package studio.luma

import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class HdrMathTest {
    private fun gray(y: Int) = 0xff000000.toInt() or (y * 0x10101)

    private fun patches(gain: Double, dx: Int = 0, dy: Int = 0, seed: Int = 42) = List(3) { tile ->
        val random = Random(seed + tile)
        val blocks = IntArray(32 * 32) { random.nextInt(24, 248) }
        NightPatch(IntArray(NightPatch.SIDE * NightPatch.SIDE) { i ->
            val x = (i % NightPatch.SIDE - dx + 48) / 8
            val y = (i / NightPatch.SIDE - dy + 48) / 8
            gray((blocks[y * 32 + x] * gain).roundToInt().coerceAtMost(255))
        })
    }

    @Test fun alignDarkAndLightDespiteClipping() {
        val ref = patches(1.0)
        for (gain in listOf(.65, 1.52)) {
            val extra = patches(gain, -9, 6)
            val exposure = requireNotNull(hdrExposure(ref, extra))
            assertEquals(gain < 1, exposure.darkExtra)
            assertEquals(Shift(-9, 6), exposure.align(ref, extra))
        }
    }

    @Test fun rejectDuplicatesAndMismatchedScenes() {
        val ref = patches(1.0)
        assertNull(hdrExposure(ref, ref))
        val extra = patches(1.5, seed = 83)
        assertNull(hdrExposure(ref, extra)?.align(ref, extra))
    }

    @Test fun protectMotionMidtonesAndEdges() {
        val light = HdrExposure(false, 1.5)
        assertEquals(gray(40), light.blend(gray(40), gray(139)))
        assertEquals(gray(40), light.blend(gray(40), 0xff3c3cca.toInt()))
        assertEquals(gray(40), light.blend(gray(40), gray(60), 0))
        assertEquals(gray(128), light.blend(gray(128), gray(192)))
        assertEquals(gray(128), HdrExposure(true, 1.5).blend(gray(128), gray(85)))
    }

    @Test fun restoreHighlightTextureAndLiftShadows() {
        val dark = HdrExposure(true, 1.5)
        val a = luminance(dark.blend(gray(255), gray(175)))
        val b = luminance(dark.blend(gray(255), gray(205)))
        assertTrue(a in 220..245 && b in (a + 1)..254)
        val light = HdrExposure(false, 1.5)
        assertTrue(luminance(light.blend(gray(40), gray(60))) in 41..55)
    }
}
