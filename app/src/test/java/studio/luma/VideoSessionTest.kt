package studio.luma

import android.Manifest
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore.Video.Media
import android.util.Range
import android.view.Surface
import androidx.camera.core.CameraInfo
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.video.VideoRecordEvent.Finalize
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoSessionTest {
    @Test fun coalescedCallbacksDoNotSendDuplicateOrBackwardsFramesToTheEncoder() {
        val order = CinemaFrameOrder()
        assertTrue(order.accept(1, 100))
        assertFalse(order.accept(1, 100))
        assertFalse(order.accept(1, 98))
        assertTrue(order.accept(1, 120))
    }

    @Test fun newInputCanRestartItsClockButRetiredInputsNeverTakeOverAgain() {
        val order = CinemaFrameOrder()
        assertTrue(order.accept(1, 300))
        // Input 2 was cancelled without a usable frame. Keep input 1 until 3 actually arrives.
        assertFalse(order.accept(2, -1))
        assertTrue(order.accept(1, 320))
        assertTrue(order.accept(3, 10))
        assertFalse(order.accept(1, 350))
        assertFalse(order.accept(2, 360))
        assertTrue(order.accept(3, 30))
    }

    @Test fun variableRangesDoNotImplyFixedVideoCadence() {
        val other = setOf(Range(15, 30), Range(24, 60), Range(15, 24), Range(60, 60))
        for (cine in listOf(false, true)) {
            val target = if (cine) Range(24, 24) else Range(30, 30)
            val alternate = if (cine) Range(30, 30) else Range(24, 24)
            assertNull(videoRate(emptySet(), cine))
            assertNull(videoRate(other + alternate, cine))
            assertEquals(target, videoRate(other + alternate + target, cine))
        }
    }

    @Test fun missingStabilizationMetadataPreservesSupportedFrameRatesAndFallbackQueriesNothing() {
        val video = VideoSession(Robolectric.buildActivity(MainActivity::class.java).get()) { fail(it) }
        var reads = 0
        val info = Proxy.newProxyInstance(CameraInfo::class.java.classLoader, arrayOf(CameraInfo::class.java)) {
            _, method, _ ->
            check(method.name == "getSupportedFrameRateRanges")
            reads++
            setOf(Range(24, 24), Range(30, 30))
        } as CameraInfo
        // This camera has no CameraX backend for optional stabilization queries.
        for (cine in listOf(false, true)) {
            val preview = video.buildPreview(info, steady = true)
            val capture = video.build(info, cinematic = cine, steady = true)
            val fps = if (cine) 24 else 30
            assertFalse(preview.isPreviewStabilizationEnabled)
            assertFalse(capture.isVideoStabilizationEnabled)
            assertEquals(Range(fps, fps), capture.targetFrameRate)
            video.bound(preview)
            assertFalse(video.stabilized)
            assertTrue(video.label.endsWith("$fps fps"))
            video.reset()

            val fallback = video.buildPreview(info, steady = false)
            video.build(info, cinematic = cine, steady = false)
            video.bound(fallback)
            assertFalse(video.stabilized)
            assertTrue(video.label.endsWith("Auto"))
            video.reset()
        }
        assertEquals(2, reads)
    }

    @Test fun steadyBadgeIncludesSharedPreviewStabilizationAndResetsOnRebind() {
        val video = VideoSession(Robolectric.buildActivity(MainActivity::class.java).get()) { fail(it) }
        val info = Proxy.newProxyInstance(CameraInfo::class.java.classLoader, arrayOf(CameraInfo::class.java)) {
            _, method, _ -> error("Compatibility path queried ${method.name}")
        } as CameraInfo
        video.build(info, cinematic = false)
        video.bound(Preview.Builder().setPreviewStabilizationEnabled(true).build())
        assertTrue(video.stabilized)
        video.reset()
        assertFalse(video.stabilized)
        assertTrue(video.label.isEmpty())
    }

    @Test fun clipsGoToTheVideoLibraryWithoutGeotagging() {
        val output = movieOutput(RuntimeEnvironment.getApplication().contentResolver)
        assertEquals(Media.EXTERNAL_CONTENT_URI, output.collectionUri)
        assertEquals("Movies/Luma", output.contentValues.getAsString(Media.RELATIVE_PATH))
        assertEquals("video/mp4", output.contentValues.getAsString(Media.MIME_TYPE))
        assertTrue(output.contentValues.getAsString(Media.DISPLAY_NAME).endsWith(".mp4"))
        assertNull(output.location)
    }

    @Test fun onlyNonemptyFinalizedClipsOrSalvageableInterruptionsEnterReview() {
        val uri = Uri.parse("content://media/external/video/media/42")
        for (error in listOf(Finalize.ERROR_NONE, Finalize.ERROR_INSUFFICIENT_STORAGE,
                Finalize.ERROR_DURATION_LIMIT_REACHED, Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
                Finalize.ERROR_SOURCE_INACTIVE)) {
            assertTrue(reviewableMovie(error, uri, 256))
            assertFalse(reviewableMovie(error, uri, 0))
            assertFalse(reviewableMovie(error, Uri.EMPTY, 256))
        }
        assertFalse(reviewableMovie(Finalize.ERROR_NO_VALID_DATA, uri, 256))
        assertFalse(reviewableMovie(Finalize.ERROR_ENCODING_FAILED, uri, 256))
        assertFalse(reviewableMovie(Finalize.ERROR_RECORDER_ERROR, uri, 256))
    }

    @Test fun unboundSessionIsSilentAndIdleRendererFailureFallsBackOnce() {
        val video = VideoSession(Robolectric.buildActivity(MainActivity::class.java).get()) { fail(it) }
        assertFalse(video.audio)
        video.toggle(0)
        assertFalse(video.active)
        video.graded = true
        var retries = 0
        video.stopThen {
            assertFalse(video.graded)
            retries++
        }
        video.stop()
        video.reset()
        assertEquals(1, retries)
        assertFalse(video.stopping)
        assertNull(video.latest)
    }

    @Test fun quarterAndHalfTurnsRotateTheFinderWithoutReorientingACapture() {
        val preview = Preview.Builder().setTargetRotation(Surface.ROTATION_0).build()
        val analysis = ImageAnalysis.Builder().setTargetRotation(Surface.ROTATION_0).build()
        val image = ImageCapture.Builder().setTargetRotation(Surface.ROTATION_90).build()
        for (rotation in listOf(Surface.ROTATION_90, Surface.ROTATION_270, Surface.ROTATION_180, Surface.ROTATION_0)) {
            rotatePreviewStreams(arrayOf(preview, analysis, image), rotation)
            assertEquals(rotation, preview.targetRotation)
            assertEquals(rotation, analysis.targetRotation)
            assertEquals(Surface.ROTATION_90, image.targetRotation)
        }
    }

    @Test fun interruptedStartupWaitsForCameraXFinalizeBeforeSwitching() {
        val messages = mutableListOf<String>()
        val video = VideoSession(Robolectric.buildActivity(MainActivity::class.java).get()) { messages.add(it) }
        val info = Proxy.newProxyInstance(CameraInfo::class.java.classLoader, arrayOf(CameraInfo::class.java)) {
            _, method, _ -> error("Standard video unexpectedly queried ${method.name}")
        } as CameraInfo
        // A real CameraX recorder without a surface stays pending until stopped.
        val capture = video.build(info, cinematic = false)
        video.audio = true
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO)
        video.toggle(Surface.ROTATION_90)
        assertFalse(video.active)
        assertFalse(video.starting)
        assertFalse(video.audio)
        assertTrue(messages.single().contains("Microphone"))
        video.toggle(Surface.ROTATION_270)
        val preview = Preview.Builder().setTargetRotation(Surface.ROTATION_270).build()
        rotatePreviewStreams(arrayOf(preview, capture), Surface.ROTATION_0)
        assertEquals(Surface.ROTATION_0, preview.targetRotation)
        assertEquals(Surface.ROTATION_270, capture.targetRotation)
        assertTrue(video.active)
        assertTrue(video.starting)
        var retries = 0
        video.stopThen { retries++ }
        video.stop()
        assertTrue(video.active && video.stopping)
        assertFalse(video.starting)
        assertEquals(0, retries)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(video.active || video.stopping || video.starting)
        assertEquals(1, retries)
        assertNull(video.latest)
        assertTrue(messages.last().contains("too short"))
    }
}
