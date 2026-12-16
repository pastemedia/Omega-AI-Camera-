package studio.luma

import android.graphics.Bitmap
import java.io.File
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
class BalanceModelTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val model get() = checkNotNull(BalanceModel.load(app))

    @Test fun validatesWeightsAndDeclinesFlatScenes() {
        val bytes = app.assets.open(BalanceModel.FILE).use { it.readBytes() }
        assertThrows(IllegalArgumentException::class.java) { BalanceModel.decode(bytes.copyOf(50)) }
        bytes[900] = (bytes[900].toInt() xor 4).toByte()
        assertThrows(IllegalArgumentException::class.java) { BalanceModel.decode(bytes) }
        assertEquals(Balance(),model.predict(intArrayOf()))
        assertEquals(Balance(),model.predict(IntArray(4096) { 0xff486745.toInt() }))
    }

    @Test fun channelCurvesKeepEndpointsAlphaAndMonotonicity() {
        for (s in listOf(-1f,1f)) {
            val params = Balance(.4f*s, -.2f*s, .14f*s, .16f*s)
            val on = BalancePass(params, 1f)
            val off = BalancePass(params, 0f)
            assertFalse(off.changed)
            assertTrue(on.changed)
            var previous = 0
            for (i in 0..255) {
                val pixel = (0x55 shl 24) or (i*0x010101)
                assertEquals(pixel,off.render(pixel))
                val out = on.render(pixel)
                if (i == 0 || i == 255) assertEquals(pixel,out)
                assertEquals(0x55, out ushr 24)
                for (shift in listOf(0,8,16)) assertTrue((out ushr shift and 255) >= (previous ushr shift and 255))
                previous = out
            }
        }
    }

    @Test fun balanceOnlyDoesNotInvokeFaceDetectionOrStyleModel() {
        val source = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(10000) { (0xff000000.toInt() or ((it%100+16)*0x010101)) + 24 }
        source.setPixels(pixels, 0, 100, 0, 0, 100, 100)
        val recipe = Look(strength = 0f, balance = .8f)
        val plan = CapturePlan.forEdit(recipe)
        val edits = PhotoEdits(app, source, detect = { error("unexpected face check") },
            predict = { _,_,_ -> error("unexpected style") })
        val target = checkNotNull(source.copy(Bitmap.Config.ARGB_8888,true))
        val trace = edits.apply(target,plan)
        assertTrue(trace.balanced && trace.changed)
        assertTrue(trace.notes.single().detail.contains("80%"))
        assertFalse(source.sameAs(target))
        assertTrue(target.sameAs(EditPreview(app,source).render(recipe)))
        val control = edits.apply(source, CapturePlan.forEdit(Look(strength=0f)))
        assertFalse(control.changed)
        assertEquals(pixels[0],source.getPixel(0,0))
    }

    @Test fun exportedReferenceChannelsMatchKotlin() {
        val folder = System.getenv("LUMA_BALANCE_PARITY")?.let(::File) ?: return
        val fixtures = folder.listFiles { f -> f.extension == "rgb" }.orEmpty()
        assertEquals(5, fixtures.size)
        val net = model
        for (file in fixtures) {
            fun pixels(path: File): IntArray {
                val raw = path.readBytes()
                return IntArray(raw.size/3) { i ->
                    ((raw[i*3].toInt() and 255) shl 16) or ((raw[i*3+1].toInt() and 255) shl 8) or
                        (raw[i*3+2].toInt() and 255)
                }
            }
            val src = pixels(file)
            val expected = pixels(folder.resolve(file.nameWithoutExtension + ".expected"))
            val pass = BalancePass(net.predict(src),1f)
            assertArrayEquals(file.name, expected, IntArray(src.size) { pass.render(src[it]) })
        }
    }
}
