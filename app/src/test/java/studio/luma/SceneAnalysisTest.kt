package studio.luma

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class SceneAnalysisTest {
    private fun preview(light: (Int, Int) -> Int) =
        IntArray(72 * 96) { light(it % 72, it / 72).coerceIn(0,255) * 0x010101 }

    @Test fun exposureFlickerDoesNotCountAsMovement() {
        val before = preview { x, y -> 24 + 2 * x + y / 2 }
        assertFalse(Scene(preview { x, y -> 60 + 2 * x + y / 2 }, before).moving)
        val clipped = preview { x, y -> (24 + 2 * x + y / 2) * 2 }
        assertFalse(Scene(clipped, before).moving)
        assertFalse(Scene(before, clipped).moving)
        assertFalse(Scene(preview { _, _ -> 138 }, preview { _, _ -> 95 }).moving)
    }

    @Test fun smallMovingSubjectSurvivesFlickerAndEqualHistograms() {
        fun subject(left: Int, light: Int) = preview { x, y ->
            if (x in left until left+8 && y in 39..46) light + 105 else light
        }
        val before = subject(17, 72)
        assertTrue(Scene(subject(35, 72), before).moving)
        assertTrue(Scene(subject(35, 112), before).moving)
        assertFalse(Scene(subject(17, 112), before).moving)
        val empty = preview { _, _ -> 72 }
        assertTrue(Scene(empty, before).moving)
        assertTrue(Scene(before, empty).moving)
    }

    @Test fun uncorrelatedSensorNoiseAndHotPixelsRemainQuiet() {
        val random = Random(731)
        fun noise() = preview { _, _ ->
            if (random.nextInt(150) == 0) 255 else 110 + random.nextInt(-26, 27)
        }
        repeat(12) {
            val scene = Scene(noise(), noise())
            assertFalse(scene.moving)
            assertFalse(scene.contrast)
        }
    }

    @Test fun backlightingBeforeClippingCanTriggerAutoHdr() {
        val backlit = preview { x, y -> if (x in 22..49 && y in 31..80) 56 else 226 }
        val scene = Scene(backlit, backlit)
        assertTrue(scene.contrast)
        assertFalse(scene.moving)
        assertFalse(Scene(preview { _, y -> if (y < 48) 108 else 205 }).contrast)
        assertFalse(Scene(preview { x, y -> if (x < 5 && y < 7) 255 else 44 }).contrast)
    }

    @Test fun blackBarsAreExcludedFromLightAndMotionMeasurements() {
        val bright = preview { _, _ -> 251 }
        val horizontal = preview { _, y -> if (y in 12..83) 251 else 0 }
        val vertical = preview { x, _ -> if (x in 8..63) 251 else 0 }
        for (bars in listOf(horizontal, vertical)) {
            val scene = Scene(bars, bright)
            assertFalse(scene.contrast)
            assertFalse(scene.moving)
            assertEquals(251, scene.average)
            assertFalse(Scene(bright, bars).moving)
        }
    }

    @Test fun firstFrameAndMismatchedSamplesAreSafe() {
        val frame = preview { _, _ -> 120 }
        assertFalse(Scene(frame).moving)
        assertFalse(Scene(frame, IntArray(100)).moving)
        assertEquals(frame.size, Scene(frame).bins.sum())
        assertFalse(Scene(intArrayOf()).contrast)
    }
}
