package studio.luma

import kotlin.random.Random
import kotlin.math.roundToInt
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

/** Fixed registration benchmark. Run by itself to inspect counts in standard output. */
class RegistrationBenchmarkTest {
    private enum class Scene(val stream: Int) { STRIPES(4), NOISY(5), NOISE_ONLY(6), UNRELATED(9) }

    private fun patch(scene: Scene, trial: Int, tile: Int, extra: Boolean, shift: Shift): NightPatch {
        val dx = if (extra) shift.dx else 0
        val dy = if (extra) shift.dy else 0
        val texture = Random(193 * trial + tile + if (extra && scene == Scene.UNRELATED) 10000 else 0)
        val noise = Random(117 * trial + tile + if (extra) 12000 else 0)
        // 8x8 tiles. Use a fixed stride to preserve the original benchmark seeds.
        val blocks = IntArray(32 * 256) { texture.nextInt(-100, 101) }
        val amplitude = if (scene == Scene.NOISY || scene == Scene.NOISE_ONLY) 15 else 5
        return NightPatch(IntArray(NightPatch.SIDE * NightPatch.SIDE) { j ->
            val x = j % NightPatch.SIDE + 48 - dx
            val y = j / NightPatch.SIDE + 48 - dy
            val block = blocks[x / 8 + (y / 8) * 256]
            val detail = when (scene) {
                Scene.STRIPES -> 42 * kotlin.math.sin(x * Math.PI * .25) +
                    32 * kotlin.math.cos(y * Math.PI * .25) + block * .04
                Scene.NOISE_ONLY -> 0.0
                else -> block * .14
            }
            (110 + detail + noise.nextInt(-amplitude, amplitude + 1)).roundToInt() * 0x10101
        })
    }

    @Test fun registrationUnderNoiseAndAmbiguity() {
        val cases = 36
        for (scene in Scene.entries) {
            val rng = Random(23145)
            // Reproduce each scene's segment in the original displacement sequence.
            repeat(scene.stream * cases * 2) { rng.nextInt(-48, 49) }
            var exact = 0
            var wrong = 0
            var skipped = 0
            repeat(cases) { trial ->
                val shift = Shift(rng.nextInt(-48, 49), rng.nextInt(-48, 49))
                val ref = List(4) { patch(scene, trial, it, false, shift) }
                val extra = List(4) { patch(scene, trial, it, true, shift) }
                val predicted = estimateShift(ref, extra)
                when {
                    predicted == null -> skipped++
                    scene == Scene.NOISE_ONLY || scene == Scene.UNRELATED -> wrong++
                    predicted == shift -> exact++
                    else -> wrong++
                }
            }
            println("$scene exact=$exact wrong=$wrong skipped=$skipped")
            assertEquals(scene.name, 0, wrong)
            if (scene == Scene.NOISY) assertEquals(cases, exact)
            if (scene == Scene.STRIPES) assertTrue(exact > 0)
        }
    }
}
