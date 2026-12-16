package studio.luma

import org.junit.Assert.*
import org.junit.Test

class RawTest {
    @Test fun eitherFileCanArriveFirst() {
        for (rawFirst in listOf(true, false)) {
            val pair = RawPair<String>()
            assertTrue(pair.empty)
            if (rawFirst) pair.raw = "dng" else pair.jpeg = "jpg"
            assertFalse(pair.empty)
            assertFalse(pair.complete)
            if (rawFirst) pair.jpeg = "jpg" else pair.raw = "dng"
            assertTrue(pair.complete)
            assertEquals("jpg", pair.jpeg)
            assertEquals("dng", pair.raw)
        }
    }

    @Test fun protectsEndpointsAndSaturatedChannels() {
        val red = 0xffff0000.toInt()
        for (mean in 0..255) {
            val tone = RawTone(intArrayOf(0x10101 * mean))
            assertEquals(-1, tone.render(-1))
            assertEquals(0xff000000.toInt(), tone.render(0xff000000.toInt()))
            assertEquals(red, tone.render(red))
            val curve = (0..255).map { tone.render(it * 0x10101) and 255 }
            assertTrue(curve.zipWithNext().all { (a, b) -> a <= b })
        }
    }

    @Test fun darkAndBrightScenesGetDifferentCorrections() {
        val mid = 0x888888
        assertTrue(RawTone(intArrayOf(0x161616)).render(mid) > mid)
        assertTrue(RawTone(intArrayOf(0xefefef)).render(mid) < mid)
    }
}
