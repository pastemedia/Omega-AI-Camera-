package studio.luma

import org.junit.Assert.*
import org.junit.Test

class ImagingTest {
    @Test fun tonalRange() {
        for (mean in 0..255) for (night in listOf(false,true)) {
            val curve=Tone(mean,night).curve
            assertEquals(0,curve.first())
            assertEquals(255,curve.last())
            assertTrue((1..255).all { curve[it]>=curve[it-1] })
        }
    }
    @Test fun nightLiftsShadows() {
        assertTrue(Tone(45,true).curve[55] > Tone(45,false).curve[55])
        assertTrue(Tone(45,false).curve[55] > 55)
    }
    @Test fun neutralGreysStayNeutral() {
        for(i in 0..255) {
            val c=i*0x10101
            val value=Tone(75,false).render(c,c,0,1f)
            assertEquals(value and 255,value shr 8 and 255)
            assertEquals(value and 255,value shr 16 and 255)
        }
    }
    @Test fun personMask() {
        val t=Tone(118,false)
        assertEquals(0xffe07011.toInt(),t.render(0xe07011,0xe07011,0x123456,1f))
        assertEquals(0xff123456.toInt(),t.render(0xe07011,0xe07011,0x123456,0f))
    }
    @Test fun maskedBackgroundDoesNotRevealOriginalTexture() {
        val tone = Tone(65, false)
        val bg = 0xff474747.toInt()
        val target = tone.render(bg, bg, bg, 1f)
        for (i in 0..255) {
            val original = i * 0x10101
            assertEquals(target, tone.render(original, original, bg, 0f))
        }
    }
    @Test fun averageChannels() {
        assertEquals(0xffabcdef.toInt(),average4(-5517841,-5517841,-5517841,-5517841))
        assertEquals(0x7f007f,average4(0xff0000,0xff0000,255,255))
    }
    @Test fun sceneAdvice() {
        val dark=IntArray(100)
        assertEquals("Try Night mode",Scene(dark).hint(Mode.AUTO))
        assertEquals("Hold steady",Scene(dark,IntArray(100){-1}).hint(Mode.AUTO))
        val backlit=Scene(IntArray(100){ if(it<50) -1 else 0 })
        assertTrue(backlit.contrast)
        assertEquals(100,backlit.bins.sum())
    }
}
