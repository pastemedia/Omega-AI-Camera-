package studio.luma

import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.provider.MediaStore.Images.Media
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SoftPhotoTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val request = CaptureInputs(Mode.AUTO, softLight = true, hdr = HdrMode.OFF)
    private fun frame(w: Int = 97, h: Int = 73): Bitmap {
        val rng = Random(37)
        val values = IntArray(w*h) { Color.BLACK or (rng.nextInt(38,79)*0x010101) }
        return Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply {
            setPixels(values,0,w,0,0,w,h)
        }
    }

    @Test fun sampleGridUsesNativeNeighboursAndReplicatesBorders() {
        for ((w,h) in listOf(1 to 1, 32 to 18, 97 to 73)) {
            val image = frame(w,h)
            image.setPixel(w/2,h/2,Color.CYAN)
            val input = softPhotoSamples(image)
            assertEquals(576*4,input.remaining())
            fun pixel(x: Int, y: Int) = image.getPixel(x.coerceIn(0,w-1),y.coerceIn(0,h-1))
            for (j in 0 until 18) for (i in 0 until 32) {
                val x = ((i+.5)*w/32).toInt()
                val y = ((j+.5)*h/18).toInt()
                val c = pixel(x,y)
                val n = luminance(pixel(x,y-1))
                val s = luminance(pixel(x,y+1))
                val e = luminance(pixel(x+1,y))
                val west = luminance(pixel(x-1,y))
                val detail = abs(luminance(c)-(n+s+e+west)/4.0).roundToInt().coerceAtMost(31)
                val grad = ((abs(n-s)+abs(west-e))/8).coerceAtMost(7)
                assertEquals(Color.red(c),input.get().toInt() and 255)
                assertEquals(Color.green(c),input.get().toInt() and 255)
                assertEquals(Color.blue(c),input.get().toInt() and 255)
                assertEquals(detail+32*grad,input.get().toInt() and 255)
            }
            assertFalse(input.hasRemaining())
        }
    }

    @Test fun fixedPointRendererTracksFloatingPointAndProtectsEdges() {
        val light = SoftLight(lift=.35f, sigma=11f, strength=.72f)
        val pass = SoftPhoto(light)
        val rng = Random(9)
        repeat(2048) {
            val base = rng.nextInt(256)
            fun channel() = (base+rng.nextInt(-20,21)).coerceIn(0,255)
            val pixels = IntArray(5) { Color.rgb(channel(),channel(),channel()) }
            val out = pass.render(pixels[0],pixels[1],pixels[2],pixels[3],pixels[4])
            val shifts = listOf(0,8,16)
            fun diff(i: Int, shift: Int) = (pixels[i] ushr shift and 255) - (pixels[0] ushr shift and 255)
            for (shift in shifts) {
                var c = (pixels[0] ushr shift and 255).toDouble()
                for (i in 1..4) {
                    val d = shifts.maxOf { abs(diff(i,it)) }
                    c += light.strength*diff(i,shift)/4.0/(1+(d/(8+2.6*light.sigma)).pow(4))
                }
                c /= 255
                val expected = 255*(c+c*(1-c)*(light.lift*(1.30-.65*c)+.12*(1-2*c)))
                assertEquals(expected,(out ushr shift and 255).toDouble(),.55)
            }
        }
        assertEquals(Color.RED,pass.render(Color.RED,Color.BLUE,Color.BLUE,Color.BLUE,Color.BLUE))
        assertEquals(Color.BLACK,pass.tone(Color.BLACK))
        assertEquals(Color.WHITE,pass.tone(Color.WHITE))
        assertEquals(pass.tone(Color.DKGRAY),pass.composite(Color.WHITE,Color.DKGRAY,0))
        assertEquals(Color.WHITE,pass.composite(Color.WHITE,Color.DKGRAY,255))
    }

    @Test fun noisyFrameUsesOriginalAdjacentRowsAndHonoursNoiseSwitch() {
        val original = frame()
        val w = original.width
        val h = original.height
        fun pixel(x: Int, y: Int) = original.getPixel(x.coerceIn(0,w-1),y.coerceIn(0,h-1))
        fun variance(source: Bitmap): Double {
            val samples = IntArray(w*h)
            source.getPixels(samples,0,w,0,0,w,h)
            val mean = samples.sumOf { luminance(it) }.toDouble()/samples.size
            return samples.sumOf { (luminance(it)-mean)*(luminance(it)-mean) }/samples.size
        }
        for (enabled in listOf(false,true)) {
            val photo = frame()
            val plan = CapturePlan.evaluate(request.copy(denoise = enabled)).afterFusion(0)
            val trace = ProcessingTrace()
            assertTrue(processPhoto(app,photo,plan,trace))
            val recipe = checkNotNull(trace.softLight)
            assertFalse(trace.noiseChecked)
            val pass = SoftPhoto(recipe)
            assertEquals(enabled,pass.smoothing)
            if (enabled) assertTrue(variance(photo) < variance(original))
            assertTrue(luminance(pass.tone(Color.DKGRAY)) > luminance(Color.DKGRAY))
            for (y in 0 until h) for (x in 0 until w) {
                val expected = pass.render(pixel(x,y),pixel(x,y-1),pixel(x,y+1),pixel(x-1,y),pixel(x+1,y))
                assertEquals(expected,photo.getPixel(x,y))
            }
            val note = plan.notes("Saved",trace).single { it.title == "Soft light" }
            assertTrue((if (enabled) "grain" else "off") in note.detail)
        }
    }

    @Test fun frozenPreviewKeepsItsOriginalAndMatchesCaptureWithAManualFilter() {
        val source = frame()
        val look = Look(strength=0f, filter=PhotoFilter.WARM, filterStrength=.55f)
        for (enabled in listOf(false,true)) {
            val base = SoftPreview(denoise=enabled,enhanced=true).prepare(app,source)
            assertFalse(base.sameAs(source))
            val preview = EditPreview(app,base)
            val plan = CapturePlan.evaluate(request.copy(denoise=enabled,look=look)).afterFusion(0)
            val saved = frame()
            assertTrue(processPhoto(app,saved,plan))
            assertTrue(saved.sameAs(preview.render(look)))
            assertTrue(base.sameAs(preview.render(Look(strength=0f))))
            assertTrue(source.sameAs(frame()))
        }
    }

    @Test fun fusedPhotosUseTheSameSinglePassAsDeviceAndSingleFrameCopies() {
        val standard = frame()
        assertTrue(processPhoto(app,standard,CapturePlan.evaluate(request).afterFusion(0)))
        for (input in listOf(request.copy(device=true), request.copy(mode=Mode.NIGHT),
                request.copy(hdr=HdrMode.ON,evRange=-6..6,evStep=.33f))) {
            val plan = CapturePlan.evaluate(input)
            val resolved = plan.afterFusion(plan.frames-1)
            if (!input.device) assertTrue(resolved[Skill.MERGED])
            assertTrue(resolved[Skill.SOFT] && !resolved[Skill.TONE] && !resolved[Skill.DENOISE])
            val photo = frame()
            val trace = ProcessingTrace()
            assertTrue(processPhoto(app,photo,resolved,trace))
            assertTrue(standard.sameAs(photo))
            assertFalse(trace.noiseChecked)
            assertEquals(1,resolved.notes("Saved",trace).count { it.title == "Soft light" })
        }
    }

    @Test fun softLightPrecedesManualFilterEvenWhenPortraitMaskFails() {
        val look = Look(strength=0f, filter=PhotoFilter.MONO, filterStrength=1f)
        val plan = CapturePlan.evaluate(request.copy(mode=Mode.PORTRAIT, blur=.7f, look=look)).afterFusion(0)
        val photo = frame().apply { eraseColor(0xff623124.toInt()) }
        val trace = ProcessingTrace()
        assertTrue(processPhoto(app,photo,plan,trace) { null })
        assertTrue(trace.blurSkipped)
        val adjusted = SoftPhoto(checkNotNull(trace.softLight)).tone(0xff623124.toInt())
        assertEquals(FilterRenderer(PhotoFilter.MONO,1f).render(adjusted),photo.getPixel(0,0))
    }

    @Test fun missingModelRestoresLegacyRulesWithoutRepeatingFusion() {
        for (input in listOf(request,request.copy(device=true),request.copy(mode=Mode.NIGHT),
                request.copy(hdr=HdrMode.ON,evRange=-6..6,evStep=.33f))) {
            val plan = CapturePlan.evaluate(input)
            val accepted = plan.frames-1
            val fallback = CapturePlan.evaluate(input.copy(softLight=false)).afterFusion(accepted)
            val actual = frame()
            val expected = frame()
            val trace = ProcessingTrace()
            assertTrue(processPhoto(app,actual,plan.afterFusion(accepted),trace,softModel={ null }))
            assertTrue(processPhoto(app,expected,fallback))
            assertTrue(actual.sameAs(expected))
            assertEquals(fallback[Skill.DENOISE],trace.noiseChecked)
            assertTrue(plan.notes("Saved",trace).any { it.title == "Soft light" && "unavailable" in it.detail })
        }
    }

    @Test fun deviceCaptureSavesASeparateSoftCopyWithoutOtherEdits() {
        val photo = frame().apply { eraseColor(Color.DKGRAY) }
        val file = folder.newFile("camera.jpg")
        file.outputStream().use { check(photo.compress(Bitmap.CompressFormat.JPEG,98,it)) }
        val original = file.readBytes()
        val store = shadowOf(app.contentResolver)
        @Suppress("DEPRECATION")
        store.setNextDatabaseIdForInserts(60)
        val first = ByteArrayOutputStream()
        val second = ByteArrayOutputStream()
        store.registerOutputStream(ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI,61),first)
        store.registerOutputStream(ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI,62),second)
        val plan = CapturePlan.evaluate(request.copy(device=true))
        assertTrue(plan.makeCopy && !plan[Skill.EDITS] && !plan[Skill.SOFTWARE])
        // Robolectric's native decoder cannot open a file descriptor directly.
        val shot = savePhoto(app,file,emptyList(),plan) {
            ImageDecoder.createSource(ByteBuffer.wrap(it.readBytes()))
        }
        assertNotEquals(shot.original,shot.result)
        assertArrayEquals(original,first.toByteArray())
        val output = checkNotNull(BitmapFactory.decodeByteArray(second.toByteArray(),0,second.size()))
        assertTrue(luminance(output.getPixel(20,20)) > luminance(Color.DKGRAY))
        assertTrue(shot.decisions.any { it.title == "Soft light" })
    }
}
