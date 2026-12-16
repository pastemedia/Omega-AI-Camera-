package studio.luma

import android.graphics.Matrix
import android.graphics.RectF
import android.util.Size
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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

    @Test fun landscapeMountsKeepTheWholeFrameAndReflectOnlyTheFront() {
        val size = faceSize(1440, 1080)
        assertEquals(Size(480, 360), size)
        for (angle in listOf(0, 90, 180, 270)) for (front in listOf(false, true)) {
            val swap = angle == 90 || angle == 270
            val m = fallbackMap(if (swap) 480 else 640, if (swap) 640 else 480, angle, front, size)
            // A viewfinder point at (25%, 75%) should land at an unstretched
            // position in the sensor frame after undoing reflection and rotation.
            val x = if (front) 480f else 160f
            val expected = when (angle) {
                0 -> floatArrayOf(x, 360f)
                90 -> floatArrayOf(360f, 640f - x)
                180 -> floatArrayOf(640f - x, 120f)
                else -> floatArrayOf(120f, x)
            }
            assertArrayEquals(expected, floatArrayOf(
                120 * m[0] + 270 * m[1] + m[2], 120 * m[3] + 270 * m[4] + m[5]), .001f)
        }
    }

    @Test fun sceneCellsCoverTheSameNormalizedViewAsFacesInBothOrientations() {
        assertEquals(Size(360, 480), faceSize(1080, 1440))
        for (size in listOf(faceSize(1080, 1440), faceSize(1440, 1080))) {
            val sample = PreviewSample(sceneGrid(size) { x, y -> y * size.width + x }, size)
            assertEquals(72 * 96, sample.pixels.size)
            assertEquals(size.width, sample.faceWidth)
            assertEquals(size.height, sample.faceHeight)
            sample.pixels.forEachIndexed { index, offset ->
                val x = offset % sample.faceWidth
                val y = offset / sample.faceWidth
                assertEquals((index % 72 + .5f) * size.width / 72, x + .5f, .5f)
                assertEquals((index / 72 + .5f) * size.height / 96, y + .5f, .5f)
            }
            val edge = sceneGrid(size) { x, y ->
                val u = (x + .5f) / size.width
                val v = (y + .5f) / size.height
                if (u in 0.79f..0.96f && v in 0.08f..0.22f) 0xffffff else 0x606060
            }
            val tip = framingTip(edge, null)!!
            assertEquals(2f/3, tip.x!!, .001f)
            assertEquals(1f/3, tip.y!!, .001f)
        }
    }

    @Test fun textureFallbackAppliesTheDisplayCorrectionAndFitCenterAtThumbnailScale() {
        val surface = Size(1080, 1440)
        val view = Size(1440, 1080)
        val target = Size(480, 360)
        val correction = Matrix().apply {
            setValues(floatArrayOf(0f, 1f, 0f, -1f, 0f, 1080f, 0f, 0f, 1f))
        }
        val rotated = ThumbnailTransform(correction, surface, view, target)
        assertEquals(Size(360, 480), rotated.source)
        val corners = floatArrayOf(0f, 0f, 360f, 480f)
        rotated.matrix.mapPoints(corners)
        assertArrayEquals(floatArrayOf(0f, 360f, 480f, 0f), corners, .001f)

        // A 16:9 source gets matching bars above and below a 4:3 view.
        val letterbox = ThumbnailTransform(Matrix().apply { setTranslate(0f, 135f) },
            Size(1440, 810), view, target)
        assertEquals(target, letterbox.source)
        val bounds = floatArrayOf(0f, 0f, 480f, 360f)
        letterbox.matrix.mapPoints(bounds)
        assertArrayEquals(floatArrayOf(0f, 45f, 480f, 315f), bounds, .001f)
    }

    @Test fun stableFacesDoNotTriggerRepeatedAutofocus() {
        val initial = RectF(.2f,.2f,.5f,.5f)
        assertTrue(needsFaceFocus(null, initial))
        assertFalse(needsFaceFocus(initial, RectF(.23f,.19f,.54f,.50f)))
        assertTrue(needsFaceFocus(initial, RectF(.6f,.2f,.9f,.5f)))
        assertTrue(needsFaceFocus(initial, RectF(.1f,.1f,.6f,.6f)))
    }
}
