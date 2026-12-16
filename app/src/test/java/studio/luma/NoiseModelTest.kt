package studio.luma

import android.graphics.Bitmap
import java.io.File
import kotlin.math.abs
import kotlin.random.Random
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
class NoiseModelTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun modelBytes() = context.assets.open(NOISE_FILE).use { it.readBytes() }

    @Test fun corruptOrTruncatedWeightsFailValidation() {
        val bytes = modelBytes()
        NoiseModel.decode(bytes)
        assertThrows(IllegalArgumentException::class.java) { NoiseModel.decode(bytes.copyOf(500)) }
        bytes[2678] = (bytes[2678].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { NoiseModel.decode(bytes) }
    }

    @Test fun cleanImageAndVerySmallCapturesBypassFiltering() {
        val net = NoiseModel.decode(modelBytes())
        assertNull(net.filter(23, 80) { _, _, _ -> fail("Insufficient tile area") })
        assertNull(net.filter(4000, 3000) { _, _, data -> data.fill(0xffccb895.toInt()) })
        assertNull(net.filter(512, 512) { x, y, data ->
            for (p in data.indices) data[p] = ((p%24+x+p/24+y)/5) * 0x010101
        })
    }

    @Test fun learnedWeightsCleanNoisyPatchesWithoutCrossingColorEdges() {
        val rng = Random(42)
        val net = NoiseModel.decode(modelBytes())
        fun grey() = -0x1000000 or (rng.nextInt(95, 142) * 0x10101)
        val filter = checkNotNull(net.filter(510, 701) { _, _, dest ->
            for (i in dest.indices) dest[i] = grey()
        })
        var original = 0L
        var corrected = 0L
        repeat(5000) {
            val c = grey()
            val v = filter.restore(c,grey(),grey(),grey(),grey())
            val oldError = (c and 255) - 118
            val newError = (v and 255) - 118
            original += oldError*oldError
            corrected += newError*newError
            assertEquals(v and 255, v ushr 8 and 255)
            assertEquals(v and 255, v ushr 16 and 255)
        }
        assertTrue("Noisy patch SSE $original → $corrected", corrected < original * .75)
        val red = 0xffee1020.toInt()
        val green = 0xff108010.toInt()
        assertEquals(red, filter.restore(red,green,green,green,green))
        assertEquals(green, filter.restore(green,green,green,green,green))
    }

    @Test fun reviewDistinguishesACleanPhotoFromAnUnavailableNoiseCheck() {
        val plan = CapturePlan.evaluate(CaptureInputs(Mode.AUTO)).afterFusion(0)
        fun explanation(side: Int): String {
            val photo = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            photo.eraseColor(0xff888888.toInt())
            val trace = ProcessingTrace()
            assertTrue(processPhoto(context, photo, plan, trace))
            photo.recycle()
            return plan.notes("Saved", trace).single { it.title == "AI noise reduction" }.detail
        }
        assertTrue("noise was low" in explanation(60))
        assertTrue("could not run" in explanation(12))
    }

    @Test fun softwarePipelineReducesNoiseAndHonorsBypasses() {
        val rng = Random(51)
        val w = 257
        val h = 231
        val pixels = IntArray(w*h) { -0x1000000 or (rng.nextInt(96,141)*0x10101) }
        fun process(enabled: Boolean, device: Boolean=false, fused: Boolean=false): IntArray {
            val photo = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            photo.setPixels(pixels,0,w,0,0,w,h)
            val plan = CapturePlan.evaluate(CaptureInputs(Mode.AUTO, device = device, denoise = enabled,
                evRange = -6..6, evStep = .33f, hdr = if (fused) HdrMode.ON else HdrMode.OFF))
            assertTrue(processPhoto(context, photo, plan.afterFusion(if (fused) 1 else 0)))
            val out = IntArray(pixels.size)
            photo.getPixels(out,0,w,0,0,w,h)
            photo.recycle()
            return out
        }
        assertArrayEquals(pixels,process(true,device=true))
        assertArrayEquals(pixels,process(true,fused=true))
        val unfiltered = process(false)
        val filtered = process(true)
        fun error(frame: IntArray) = frame.sumOf { abs((it and 255) - 118) }
        assertTrue(error(filtered) < error(unfiltered)*.85)
        assertTrue(abs(error(unfiltered)-error(pixels)) < error(pixels)*.02)
    }

    @Test fun packedChannelsAndTrainingReferenceAgree() {
        val random = Random(29)
        repeat(1000) {
            val p = IntArray(4) { random.nextInt() }
            val avg = average4(p[0],p[1],p[2],p[3])
            for (shift in listOf(0,8,16,24)) {
                val expected = (p.sumOf { it ushr shift and 255 } + 2) / 4
                assertEquals(expected, avg ushr shift and 255)
            }
        }
        // Optional full-image parity check for runs of training/train.py --export.
        val folder = System.getenv("LUMA_PARITY_DIR")?.let(::File) ?: return
        val shapes = folder.listFiles { f -> f.extension == "shape" }.orEmpty()
        assertTrue(shapes.isNotEmpty())
        for (f in shapes) {
            val (w,h,bucket) = f.readText().split(' ').map { it.toInt() }
            val input = folder.resolve(f.nameWithoutExtension+".input.rgb").readBytes()
            val target = folder.resolve(f.nameWithoutExtension+".expected.rgb").readBytes()
            fun rgb(bytes: ByteArray, i: Int): Int = -0x1000000 or
                ((bytes[3*i].toInt() and 255) shl 16) or
                ((bytes[3*i+1].toInt() and 255) shl 8) or (bytes[3*i+2].toInt() and 255)
            val pixels = IntArray(w*h) { rgb(input,it) }
            val photo = Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
            val filter = NoiseReduction.prepare(context,photo)
            assertEquals(f.name,bucket,filter?.bucket ?: 0)
            for (i in pixels.indices) {
                val x = i%w
                val actual = filter?.restore(pixels[i],
                    pixels[if(i<w) i else i-w],pixels[if(i>=w*(h-1)) i else i+w],
                    pixels[if(x==0) i else i-1],pixels[if(x==w-1) i else i+1]) ?: pixels[i]
                if (actual != rgb(target,i)) fail("Output differs from Python on ${f.name} pixel $i")
            }
            println("Matched ${f.nameWithoutExtension} at $w x $h, noise level $bucket")
            photo.recycle()
        }
    }
}
