package studio.luma

import org.junit.Assert.*
import org.junit.Test

class CaptureTest {
    @Test fun autoBracketsOnlyWhenAStillHighContrastSceneNeedsIt() {
        fun extra(contrast: Boolean, moving: Boolean, flash: Boolean) =
            CapturePlan.evaluate(CaptureInputs(Mode.AUTO, evStep = 1f/3, evRange = -6..6, flash = flash,
                scene = SceneEvidence(fresh=true, steady=true, contrast=contrast, motion=moving))).bracket
        assertEquals(listOf(-4,4), extra(true,false,false))
        assertTrue(extra(false,false,false).isEmpty())
        assertTrue(extra(true,true,false).isEmpty())
        assertTrue(extra(true,false,true).isEmpty())
    }

    @Test fun respectsExposureLimitsAndManualEV() {
        fun extra(base: Int, mode: HdrMode = HdrMode.ON, step: Float = .5f) =
            CapturePlan.evaluate(CaptureInputs(Mode.AUTO, baseEv=base, evStep=step, evRange=-3..3, hdr=mode)).bracket
        assertEquals(listOf(-2,3),extra(1))
        assertEquals(listOf(0),extra(3))
        assertEquals(listOf(0),extra(-3))
        assertTrue(extra(0,HdrMode.OFF).isEmpty())
        assertTrue(extra(0,step = Float.NaN).isEmpty())
        assertTrue(extra(0,step = 0f).isEmpty())
    }

    @Test fun packsRgbInSeparatePlanes() {
        val input = intArrayOf(0xffff0000.toInt(),0xff00ff00.toInt(),0xff0000ff.toInt())
        assertArrayEquals(floatArrayOf(1f,0f,0f,0f,1f,0f,0f,0f,1f),planarInput(input),0f)
    }

    @Test fun validatesAndScalesModelRecipes() {
        val input = FloatArray(21){.5f}
        input[0] = .25f
        input[2] = .75f
        input[17] = -.3f
        val recipe = checkNotNull(decodeRecipe(input))
        assertEquals(-1f, recipe[0], 1e-6f)
        assertEquals(.5f, recipe[2], 1e-6f)
        assertEquals(.15f, recipe[11], 1e-6f)
        assertEquals(-.3f, recipe[17], 1e-6f)
        assertNull(decodeRecipe(input.copyOf(20)))
        assertNull(decodeRecipe(input.copyOf().apply { this[8] = .2f }))
        assertNull(decodeRecipe(input.copyOf().apply { this[2] = Float.NaN }))
    }
}
