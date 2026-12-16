package studio.luma

import android.graphics.Bitmap
import java.io.File
import kotlin.random.Random
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FusionTest {
    @Test fun shiftedFramesDoNotWrapOrLosePartialBands() {
        val base = Bitmap.createBitmap(167, 171, Bitmap.Config.ARGB_8888)
        val input = Bitmap.createBitmap(167, 171, Bitmap.Config.ARGB_8888)
        base.eraseColor(0xff000000.toInt())
        input.transformBands { _, x, y -> 0xff010000.toInt() or (y shl 8) or x }
        val bands = FrameBands(base)
        assertTrue(bands.blend(input, Shift(-3, 7)) { _, pixel, _ -> pixel })
        assertEquals(0xff000000.toInt(), base.getPixel(2, 4))
        assertEquals(0xff010700.toInt(), base.getPixel(3, 0))
        assertEquals(input.getPixel(163, 170), base.getPixel(166, 163))
        assertEquals(0xff000000.toInt(), base.getPixel(166, 164))
        assertFalse(bands.blend(input, Shift(-3, 7)) { _, pixel, _ -> pixel })
    }

    @Test fun nightDiscardsUnusableFramesAndBlendsTheRest() {
        val ref = Bitmap.createBitmap(173, 179, Bitmap.Config.ARGB_8888)
        ref.eraseColor(0xff404040.toInt())
        val cache = RuntimeEnvironment.getApplication().cacheDir
        fun jpeg(gray: Int) = File(cache, "night-$gray.jpg").also { file ->
            val input = Bitmap.createBitmap(173, 179, Bitmap.Config.ARGB_8888)
            input.eraseColor(0xff000000.toInt() or (gray * 0x10101))
            file.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.JPEG, 98, it)) }
        }
        val input = { file: File -> android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(file.readBytes())) }
        assertEquals(0, stackNight(ref, listOf(File(cache, "missing.jpg"), jpeg(184)), input))
        assertEquals(1, stackNight(ref, listOf(jpeg(74)), input))
        assertTrue((ref.getPixel(172, 178) and 255) in 68..70)
    }

    @Test fun combinesActualJpegBracketsAndSkipsDamagedExtras() {
        val random = Random(82)
        val tiles = IntArray(32*32) { random.nextInt(16,300) }
        fun exposure(gain: Float): Bitmap {
            val bitmap = Bitmap.createBitmap(256,256,Bitmap.Config.ARGB_8888)
            val array = IntArray(256*256) { i ->
                val value = tiles[i%256/8 + (i/256/8)*32]
                0xff000000.toInt() or ((value*gain).roundToInt().coerceIn(0,255)*0x10101)
            }
            bitmap.setPixels(array,0,256,0,0,256,256)
            return bitmap
        }
        val ref = exposure(1f)
        val cache = RuntimeEnvironment.getApplication().cacheDir
        val files = listOf(.65f,1.5f).map { gain ->
            File(cache,"sample-$gain.jpg").also { file ->
                file.outputStream().use { assertTrue(exposure(gain).compress(Bitmap.CompressFormat.JPEG,98,it)) }
            }
        }
        // Robolectric's native ImageDecoder does not implement the Android
        // file descriptor binding. Feed it the exact JPEG bytes instead.
        val input = { file: File -> android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(file.readBytes())) }
        assertEquals(0, fuseHdr(ref,listOf(File(cache,"missing.jpg")),input))
        assertEquals(2, fuseHdr(ref,files,input))
        assertFalse(ref.sameAs(exposure(1f)))
    }
}
