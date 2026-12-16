package studio.luma

import android.graphics.RectF
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreviewSamplerTest {
    @Test fun viewCoordinatesRotateAndMirrorForEachSensorMount() {
        fun topLeft(rotation: Int, front: Boolean): FloatArray {
            val side = rotation == 90 || rotation == 270
            val matrix = fallbackMap(if (side) 480 else 360, if (side) 360 else 480, rotation, front)
            return floatArrayOf(matrix[2], matrix[5])
        }
        assertArrayEquals(floatArrayOf(0f, 0f), topLeft(0, false), .001f)
        assertArrayEquals(floatArrayOf(360f, 0f), topLeft(0, true), .001f)
        assertArrayEquals(floatArrayOf(0f, 360f), topLeft(90, false), .001f)
        assertArrayEquals(floatArrayOf(0f, 0f), topLeft(90, true), .001f)
        assertArrayEquals(floatArrayOf(360f, 480f), topLeft(180, false), .001f)
        assertArrayEquals(floatArrayOf(0f, 480f), topLeft(180, true), .001f)
        assertArrayEquals(floatArrayOf(480f, 0f), topLeft(270, false), .001f)
        assertArrayEquals(floatArrayOf(480f, 360f), topLeft(270, true), .001f)
    }

    @Test fun letterboxingIsCenteredForNonFourByThreeStreams() {
        val m = fallbackMap(1280,720,90,false)
        assertEquals(640f, 180*m[0] + 240*m[1] + m[2], .001f)
        assertEquals(360f, 180*m[3] + 240*m[4] + m[5], .001f)
        assertTrue(m[5] > 720f)
    }

    @Test fun stableFacesDoNotTriggerRepeatedAutofocus() {
        val initial = RectF(.2f,.2f,.5f,.5f)
        assertTrue(needsFaceFocus(null, initial))
        assertFalse(needsFaceFocus(initial, RectF(.23f,.19f,.54f,.50f)))
        assertTrue(needsFaceFocus(initial, RectF(.6f,.2f,.9f,.5f)))
        assertTrue(needsFaceFocus(initial, RectF(.1f,.1f,.6f,.6f)))
    }
}
