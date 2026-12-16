package studio.luma

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import java.security.MessageDigest
import kotlin.math.abs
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
class SkinModelTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val face get() = FaceRegion(
        RectF(0f,0f,129f,129f), PointF(32f,64f), PointF(96f,64f), PointF(64f,96f),
        PointF(39f,64f + .91f*64), PointF(89f,64f + .91f*64)
    )
    private val base = 0xffa0785a.toInt()

    @Test fun damagedTruncatedAndUnsafeWeightsFallBack() {
        val bytes = context.assets.open(SkinModel.ASSET).use { it.readBytes() }
        assertNotNull(SkinModel.decode(bytes))
        assertNull(SkinModel.decode(bytes.copyOf(600)))
        bytes[10] = 0xff.toByte()
        assertNull(SkinModel.decode(bytes))
        // A valid checksum cannot authorize smoothing over half a local difference.
        MessageDigest.getInstance("SHA-256").digest(bytes.copyOf(4100)).copyInto(bytes, 4100)
        assertNull(SkinModel.decode(bytes))
    }

    @Test fun pixelChangesMatchTrainingProgramWithAndWithoutTheModel() {
        fun fingerprint(net: SkinModel?): String {
            val input = IntArray(129*129) {
                val x = it % 129
                val y = it / 129
                base + ((x*131 + y*107 + x*y*73 + (x xor y)*3) % 19 - 9) * 0x010101
            }
            val photo = Bitmap.createBitmap(129,129,Bitmap.Config.ARGB_8888)
            photo.setPixels(input,0,129,0,0,129,129)
            assertTrue(FaceRetouch.apply(photo,listOf(face),1f,net))
            val result = IntArray(input.size)
            photo.getPixels(result,0,129,0,0,129,129)
            val changes = ByteArray(input.size) {
                val diff = result[it] - input[it]
                assertEquals(0,diff % 0x010101)
                assertTrue(abs(diff) <= 5 * 0x010101)
                (diff / 0x010101).toByte()
            }
            return MessageDigest.getInstance("SHA-256").digest(changes).joinToString("") { "%02x".format(it) }
        }
        // From training/skin/metrics.json. Covers all 16,641 output pixels.
        assertEquals("75c82f1fe1818441f94a880d164b8366e257f61b5bcb9b8ce0651b8ed49bc258", fingerprint(null))
        assertEquals("b4125fbafdd013f602654357acbb115668686825164113e115e2e530cfedb469",
            fingerprint(checkNotNull(SkinModel.load(context))))
    }

    @Test fun modelHonorsOffLandmarksAndHardEdges() {
        val net = checkNotNull(SkinModel.load(context))
        val photo = Bitmap.createBitmap(129,129,Bitmap.Config.ARGB_8888)
        photo.eraseColor(base)
        photo.setPixel(32,64,base + 10 * 0x010101)
        photo.setPixel(64,96,base - 10 * 0x010101)
        photo.setPixel(39,122,base + 8 * 0x010101)
        photo.setPixel(27,96,base + 42 * 0x010101)
        photo.setPixel(101,96,0xff62a090.toInt())
        assertFalse(FaceRetouch.apply(photo,listOf(face),1f,net))
        photo.setPixel(64,24,base + 10 * 0x010101)
        assertFalse(FaceRetouch.apply(photo,listOf(face),0f,net))
        assertFalse(FaceRetouch.apply(photo,emptyList(),1f,net))
        assertTrue(FaceRetouch.apply(photo,listOf(face),1f,net))
        assertEquals(base + 10 * 0x010101,photo.getPixel(32,64))
        assertEquals(base + 42 * 0x010101,photo.getPixel(27,96))
        assertEquals(0xff62a090.toInt(),photo.getPixel(101,96))
    }
}
