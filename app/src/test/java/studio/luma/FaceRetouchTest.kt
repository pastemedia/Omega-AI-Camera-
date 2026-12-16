package studio.luma

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FaceRetouchTest {
    private val face get() = FaceRegion(
        RectF(20f, 20f, 180f, 220f),
        PointF(68f, 108f), PointF(132f, 108f), PointF(100f, 141f),
        PointF(75f, 166f), PointF(125f, 166f)
    )

    private val base = 0xff996642.toInt()
    private val step = 0x010101

    private fun photo(color: Int = base) =
        Bitmap.createBitmap(200, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Test fun disabledOrUnreliableInputsLeaveEveryPixelIntact() {
        val bitmap = photo()
        bitmap.setPixel(63,139,base + 10*step)
        val original = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        assertFalse(FaceRetouch.apply(bitmap, emptyList(), 1f))
        assertFalse(FaceRetouch.apply(bitmap, listOf(face), 0f))
        assertFalse(FaceRetouch.apply(bitmap, listOf(face), Float.NaN))
        assertFalse(FaceRetouch.apply(bitmap, listOf(face.copy(nose = null)), 1f))
        assertFalse(FaceRetouch.apply(bitmap, listOf(face.copy(eyeB = face.eyeA)), 1f))
        assertFalse(FaceRetouch.apply(original, listOf(face), 1f))
        assertTrue(original.sameAs(bitmap))
    }

    @Test fun landmarkRegionsAndBackgroundAreProtected() {
        val image = photo()
        val protected = listOf(3 to 4, 20 to 41, 68 to 108, 132 to 108, 68 to 90,
            132 to 90, 100 to 141, 75 to 166, 125 to 166, 100 to 161, 100 to 200)
        for ((x,y) in protected) image.setPixel(x, y, base + 10*step)
        val original = image.copy(Bitmap.Config.ARGB_8888, false)
        assertFalse(FaceRetouch.apply(image, listOf(face), 1f))
        assertTrue(original.sameAs(image))
    }

    @Test fun smoothsGentlyAcrossTonesAndPreservesChroma() {
        for (color in listOf(0xff42291c.toInt(), base, 0xffebc6af.toInt())) {
            fun processed(strength: Float): Int {
                val image = photo(color)
                image.setPixel(63,139,color + 10*step)
                image.setPixel(137,139,color - 10*step)
                image.setPixel(100,68,color + 10*step)
                assertTrue(FaceRetouch.apply(image, listOf(face), strength))
                val p = image.getPixel(63,139)
                assertEquals(p, image.getPixel(100,68))
                assertTrue(image.getPixel(137,139) in (color - 10*step + 1) until color)
                assertEquals(0, (p - color) % step)
                return p
            }
            val full = processed(1f)
            val light = processed(.4f)
            assertTrue(full > color && full < light && light < color + 10*step)
        }
    }

    @Test fun strongEdgesAndForeignColoursDoNotBleed() {
        val image = photo()
        for (y in 118..150) for (x in 46..63) image.setPixel(x, y, base - 45*step)
        image.setPixel(137, 139, 0xff62a090.toInt())
        val original = image.copy(Bitmap.Config.ARGB_8888, false)
        assertFalse(FaceRetouch.apply(image, listOf(face), 1f))
        assertTrue(original.sameAs(image))
    }

    @Test fun rollChangesTheMaskAndPreservesEyeDetails() {
        val tilted = FaceRegion(RectF(0f, 40f, 200f, 200f),
            PointF(112f, 88f), PointF(112f, 152f), PointF(79f, 120f),
            PointF(54f, 95f), PointF(54f, 145f))
        val image = photo()
        image.setPixel(112, 88, base + 10*step)
        image.setPixel(81, 83, base + 10*step)
        assertTrue(FaceRetouch.apply(image, listOf(tilted), 1f))
        assertEquals(base + 10*step, image.getPixel(112, 88))
        assertTrue(image.getPixel(81,83) < base + 10*step)
    }
}
