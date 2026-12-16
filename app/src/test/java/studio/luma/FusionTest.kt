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
