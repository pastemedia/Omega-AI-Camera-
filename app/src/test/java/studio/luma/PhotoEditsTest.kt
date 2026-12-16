package studio.luma

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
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
class PhotoEditsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val colour = 0xffb5764c.toInt()
    private fun frame() = Bitmap.createBitmap(200, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }

    @Test fun settingsSurviveRestartAndOlderPreferencesNeverEnableNewEffects() {
        val prefs = app.getSharedPreferences("capture", Context.MODE_PRIVATE)
        prefs.edit().putInt("style", 4).putFloat("intensity", .8f).apply()
        assertEquals(Look(PhotoStyle.FILM, .8f), Look.restore(prefs))
        val changed = Look(PhotoStyle.MOODY, .3f, .55f, PhotoFilter.MONO, .91f)
        changed.save(prefs)
        assertEquals(changed, Look.restore(prefs))
        prefs.edit().putFloat("retouch", Float.NaN).putInt("style", 98)
            .putFloat("intensity", -1f).putString("filter", "unknown").putFloat("filterStrength", 3f).apply()
        val safe = Look.restore(prefs)
        assertEquals(Look(strength = 0f, filterStrength = 1f), safe)
        assertFalse(safe.hasEdits)
    }

    @Test fun manualFiltersMatchCaptureAndReviewWithoutTouchingTheInputFrame() {
        val source = frame()
        val preview = EditPreview(app, source)
        for (filter in PhotoFilter.entries.filter { it != PhotoFilter.AUTO && it != PhotoFilter.NONE }) {
            val look = Look(strength = 0f, filter = filter, filterStrength = .93f)
            val shown = preview.render(look)
            val capture = frame()
            val plan = CapturePlan.evaluate(CaptureInputs(Mode.AUTO, device = true, look = look)).afterFusion(0)
            val trace = ProcessingTrace()
            assertTrue(processPhoto(app, capture, plan, trace))
            assertTrue(capture.sameAs(shown))
            assertFalse(source.sameAs(shown))
            assertEquals(filter, trace.edits.appliedFilter)
            assertTrue(plan.notes("Saved", trace).any { it.title == "Filter" && filter.title in it.detail })
        }
        assertTrue(source.sameAs(frame()))
        assertTrue(source.sameAs(preview.render(Look(strength = 0f))))
    }

    @Test fun retouchAndStyleShareOneFrameCheckAndCachePredictionsAcrossSliderChanges() {
        val source = frame()
        source.setPixel(63, 139, colour + 10 * 0x010101)
        var checks = 0
        var predictions = 0
        val edits = PhotoEdits(app, source, detect = {
            checks++
            listOf(FaceRegion(RectF(20f,20f,180f,220f), PointF(68f,108f), PointF(132f,108f),
                PointF(100f,141f), PointF(75f,166f), PointF(125f,166f)))
        }, predict = { _,_,_ -> predictions++; null })
        val base = Look(PhotoStyle.FILM, .5f, 0f, PhotoFilter.COOL)
        fun apply(look: Look): EditTrace {
            val target = checkNotNull(source.copy(Bitmap.Config.ARGB_8888, true))
            return edits.apply(target, CapturePlan.forEdit(look))
        }
        assertTrue(apply(base).style!!.detail.contains("local image statistics"))
        assertEquals(0, checks)
        for (strength in listOf(.35f, .55f, .8f)) {
            val trace = apply(base.copy(retouch = strength, strength = strength))
            assertTrue(trace.retouched)
            assertEquals(listOf("Face retouch", "Photo style", "Filter"), trace.notes.map { it.title })
        }
        apply(base.copy(filter = PhotoFilter.AUTO))
        assertEquals(1, checks)
        assertEquals(1, predictions)
        assertEquals(colour + 10 * 0x010101, source.getPixel(63,139))
    }

    @Test fun unavailableFaceDetectionSkipsOnlyTheDependentEffects() {
        val image = frame()
        val edits = PhotoEdits(app, image, detect = { null }, predict = { _,_,_ -> fail("style disabled"); null })
        val look = Look(strength = 0f, retouch = .6f, filter = PhotoFilter.AUTO)
        val skipped = edits.apply(image, CapturePlan.forEdit(look))
        assertFalse(skipped.changed)
        assertTrue(image.sameAs(frame()))
        assertTrue(skipped.notes.all { "unavailable" in it.detail })
        val manual = edits.apply(image, CapturePlan.forEdit(look.copy(filter = PhotoFilter.SEPIA)))
        assertFalse(manual.retouched)
        assertEquals(PhotoFilter.SEPIA, manual.appliedFilter)
        assertFalse(image.sameAs(frame()))
    }

    @Test fun missingPortraitMaskDoesNotDiscardAnIndependentFilter() {
        val look = Look(strength = 0f, filter = PhotoFilter.MONO, filterStrength = 1f)
        val request = CaptureInputs(Mode.PORTRAIT, blur = .5f, look = look)
        val plan = CapturePlan.evaluate(request).afterFusion(0)
        for (failed in listOf(false, true)) {
            val input = frame()
            val trace = ProcessingTrace()
            assertTrue(processPhoto(app, input, plan, trace) {
                if (failed) error("Segmentation failure") else null
            })
            assertTrue(trace.blurSkipped && !trace.maskUsed && !trace.depthUsed)
            assertTrue(plan.notes("Saved", trace).any { "skipped blur" in it.detail })
            assertEquals(FilterRenderer(PhotoFilter.MONO, 1f).render(colour), input.getPixel(0, 0))
        }
        val none = CapturePlan.evaluate(request.copy(enhance = false)).afterFusion(0)
        val untouched = frame()
        assertFalse(processPhoto(app, untouched, none) { null })
        assertTrue(untouched.sameAs(frame()))
    }

    @Test fun filterRunsAfterStyleAndNeverGetsAppliedTwice() {
        val image = frame()
        val samples = sampleColours(image)
        val look = Look(PhotoStyle.CINEMA, .65f, filter = PhotoFilter.MONO, filterStrength = 1f)
        val renderer = StyleRenderer(look.style, samples, look.strength, null, image.width, image.height)
        val filter = FilterRenderer(PhotoFilter.MONO, 1f)
        val edits = PhotoEdits(app, image, samples, detect = { error("Unexpected detector") },
            predict = { _,_,_ -> null })
        edits.apply(image, CapturePlan.forEdit(look))
        for (x in listOf(0,50,100)) {
            assertEquals(filter.render(renderer.render(colour,x,80)), image.getPixel(x,80))
        }
    }
}
