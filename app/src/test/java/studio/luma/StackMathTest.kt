package studio.luma

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class StackMathTest {
    private fun gray(v: Int) = 0xff000000.toInt() or (v * 0x10101)
    private fun patch(dx: Int, dy: Int, seed: Int = 7, exposure: Int = 0): NightPatch {
        val blocks = IntArray(1024) { Random(seed + it).nextInt(30, 160) }
        val noise = Random(dx * 71 + dy)
        return NightPatch(IntArray(NightPatch.SIDE * NightPatch.SIDE) {
            val x = (it % NightPatch.SIDE - dx + 48) / 8
            val y = (it / NightPatch.SIDE - dy + 48) / 8
            gray(blocks[y * 32 + x] + noise.nextInt(-4, 5) + exposure)
        })
    }

    @Test fun integerShiftsAndMovingPatch() {
        val ref = List(4) { patch(0, 0, 1000 * it) }
        for (delta in listOf(Shift(11, -6), Shift(-3, 2), Shift(-48, 48))) {
            val inputs = List(4) { patch(delta.dx, delta.dy, if (it == 0) 27 else 1000 * it) }
            assertEquals(delta, estimateShift(ref, inputs))
        }
    }

    @Test fun rejectsUnrelatedFramesAndExposureJump() {
        val ref = listOf(patch(0, 0))
        assertNull(estimateShift(ref, listOf(patch(0, 0, 20000))))
        assertNull(estimateShift(ref, listOf(patch(5, -3, exposure = 50))))
    }

    @Test fun featurelessImageUsesZeroShift() {
        val blank = listOf(NightPatch(IntArray(NightPatch.SIDE * NightPatch.SIDE) { gray(42) }))
        assertEquals(Shift(0, 0), estimateShift(blank, blank))
    }

    @Test fun combinesNoiseAndRejectsMovement() {
        val mean = combineNightPixel(gray(55), gray(65), 128)
        assertEquals(gray(60), mean)
        assertEquals(gray(59), combineNightPixel(mean, gray(57), 85))
        assertEquals(mean, combineNightPixel(mean, gray(200), 85))
        assertEquals(mean, combineNightPixel(mean, 0xff3c003c.toInt(), 128))
        assertEquals(0xff2e8037.toInt(), combineNightPixel(0xff308534.toInt(), 0xff2c7b3a.toInt(), 128))
    }
}
