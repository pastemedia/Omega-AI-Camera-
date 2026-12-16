package studio.luma

import org.junit.Assert.*
import org.junit.Test

class StyleRendererTest {
    private val scene = IntArray(256) { 0x010101 * it }
    private val identity = FloatArray(21).apply {
        for (i in 0..4) this[i + 6] = i * .25f
    }

    @Test fun matchesModelOrderAndGivesDistinctTreatments() {
        assertEquals(listOf("Natural","Vivid","Cinema","Portrait","Film","Moody"), PhotoStyle.entries.map { it.title })
        val results = PhotoStyle.entries.map { style ->
            val render = StyleRenderer(style,scene,1f)
            listOf(0xff355a90.toInt(),0xffaa9988.toInt(),0xff446633.toInt()).map { render.render(it, 0, 0) }
        }
        assertEquals(6,results.distinct().size)
    }

    @Test fun neutralRecipeAndZeroStrengthAreExact() {
        val neutral = StyleRenderer(PhotoStyle.NATURAL,scene,1f,identity)
        val disabled = StyleRenderer(PhotoStyle.FILM,scene,0f)
        for (i in 0..255) {
            val pixel = 0x71000000 or (i shl 16) or ((255 - i) shl 8) or (i / 2)
            assertEquals(pixel,neutral.render(pixel,i,i))
            assertEquals(pixel,disabled.render(pixel,i,i))
        }
    }

    @Test fun fallbackAdaptsToExposureAndProtectsHighlights() {
        val low = StyleRenderer(PhotoStyle.NATURAL, intArrayOf(0x202020),1f)
        val high = StyleRenderer(PhotoStyle.NATURAL,intArrayOf(0xeeeeee),1f)
        assertTrue(low.render(0x828282,0,0) > high.render(0x828282,0,0))
        assertEquals(-1,low.render(-1,0,0))
        assertEquals(0,high.render(0,0,0))
        for (render in listOf(low,high)) {
            val ramp = scene.map { luminance(render.render(it,0,0)) }
            assertTrue(ramp.zipWithNext().all { (a,b) -> a <= b && b - a <= 3 })
        }
    }

    @Test fun malformedRecipeFallsBackAndFilmGrainRepeats() {
        val valid = StyleRenderer(PhotoStyle.FILM,scene,1f)
        val bad = StyleRenderer(PhotoStyle.FILM,scene,1f,identity.clone().apply { this[11]=Float.NaN })
        val tooShort = StyleRenderer(PhotoStyle.FILM,scene,1f,floatArrayOf(1f))
        val output = (0..12).map {
            val pixel = valid.render(0x808080,it,1)
            assertEquals(pixel,bad.render(0x808080,it,1))
            assertEquals(pixel,tooShort.render(0x808080,it,1))
            pixel
        }
        assertTrue(output.distinct().size>1)
    }

    @Test fun warmHuesReceiveLessSaturationAndVignetteHasNoCentreBias() {
        val sat = StyleRenderer(PhotoStyle.VIVID,scene,1f,identity.clone().apply { this[13]=1f })
        fun colourRange(rgb: Int) = kotlin.math.abs((rgb shr 16 and 255) - (rgb and 255))
        assertTrue(colourRange(sat.render(0xb98b69,0,0)) < colourRange(sat.render(0x698bb9,0,0)))
        val edge = StyleRenderer(PhotoStyle.CINEMA,scene,1f,identity.clone().apply { this[16]=1f },101,201)
        assertEquals(0x787878,edge.render(0x787878,50,100))
        assertTrue(edge.render(0x787878,0,0)<0x787878)
        assertEquals(edge.render(0x787878,0,0),edge.render(0x787878,100,200))
    }
}
