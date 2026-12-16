package studio.luma

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Range
import android.util.Rational
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraControl
import androidx.camera.core.FocusMeteringResult
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.compose.ui.geometry.Offset
import androidx.camera.core.ExposureState
import androidx.camera.core.ZoomState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material3.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.MutableLiveData
import java.io.File
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private inline fun <reified T> stub(crossinline answer: (String) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader,arrayOf(T::class.java)) { obj, method, args ->
        when (method.name) {
            "equals" -> obj === args?.firstOrNull()
            "hashCode" -> System.identityHashCode(obj)
            "toString" -> T::class.java.simpleName
            else -> answer(method.name)
        }
    } as T

@android.annotation.SuppressLint("RestrictedApi")
private fun previewCamera(pendingEv: MutableList<CallbackToFutureAdapter.Completer<Int>>? = null): Camera {
    val exposure = stub<ExposureState> {
        when (it) {
            "isExposureCompensationSupported" -> true
            "getExposureCompensationRange" -> Range(-6,6)
            "getExposureCompensationStep" -> Rational(1,3)
            else -> 0
        }
    }
    val zoom = MutableLiveData(stub<ZoomState> {
        when (it) {
            "getMinZoomRatio" -> .5f
            "getMaxZoomRatio" -> 5f
            else -> 1f
        }
    })
    val info = stub<CameraInfo> {
        when (it) {
            "hasFlashUnit" -> true
            "isFocusMeteringSupported" -> true
            "getExposureState" -> exposure
            "getZoomState" -> zoom
            else -> error(it)
        }
    }
    val control = stub<CameraControl> {
        when (it) {
            "startFocusAndMetering" -> CallbackToFutureAdapter.getFuture<FocusMeteringResult> { reply ->
                reply.set(FocusMeteringResult.create(true))
                "mock AF"
            }
            "cancelFocusAndMetering" -> CallbackToFutureAdapter.getFuture<Void> { reply ->
                reply.set(null)
                "release AF"
            }
            "setExposureCompensationIndex" -> CallbackToFutureAdapter.getFuture<Int> { reply ->
                if (pendingEv == null) reply.set(0) else pendingEv.add(reply)
                "mock EV"
            }
            "setZoomRatio" ->
                CallbackToFutureAdapter.getFuture<Void> { reply -> reply.set(null); "mock camera" }
            else -> error(it)
        }
    }
    return stub<Camera> {
        when (it) {
            "getCameraInfo" -> info
            "getCameraControl" -> control
            else -> error(it)
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameraUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val active = mutableStateOf(true)
    private var shots = 0
    private val windowSize = mutableStateOf<DpSize?>(null)
    private val previewDir = System.getenv("LUMA_PREVIEW_DIR")?.let(::File)

    private fun showCamera(): Lens = with(compose) {
        val sample = previewDir?.resolve("finderview.jpg")?.takeIf { it.isFile }?.readBytes()?.let {
            BitmapFactory.decodeByteArray(it,0,it.size).asImageBitmap()
        }
        runOnUiThread {
            val lens = Lens(activity).apply { camera = previewCamera(); flipAvailable = true }
            activity.setContent {
                MaterialTheme(colorScheme=darkColorScheme(primary=gold,onPrimary=Color.Black,background=Color.Black)) {
                    Box(Modifier.fillMaxSize()) {
                        val size = windowSize.value
                        Surface(if (size == null) Modifier.fillMaxSize() else Modifier.size(size),
                            color=Color.Black,contentColor=Color.White) {
                            CameraScreen(lens,0f,active.value,shoot = { shots++ }) {
                                if (size != null) AndroidView({ lens.view }, Modifier.fillMaxSize())
                                else if (sample != null) Image(sample,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                            }
                        }
                    }
                }
            }
            lens
        }
    }

    // Optional renders use a local fixture. The normal suite needs no photo or camera.
    private fun render(name: String, sheet: Boolean = false) {
        val directory = previewDir ?: return
        val bitmap = compose.runOnIdle {
            val decor = compose.activity.window.decorView
            val root = if (sheet) android.view.inspector.WindowInspector.getGlobalWindowViews()
                .last { it !== decor } else decor
            Bitmap.createBitmap(root.width,root.height,Bitmap.Config.ARGB_8888).also {
                root.draw(android.graphics.Canvas(it))
            }
        }
        directory.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
    }

    @Test @Config(qualifiers = "w852dp-h393dp-land-xxhdpi")
    fun landscapePhotoAndVideoUseFullProportionsAndKeepTheShutterOnTheRight(): Unit = with(compose) {
        val lens = showCamera()
        try {
            val finder = onNodeWithContentDescription("Viewfinder")
            val shutter = onNodeWithContentDescription("Take photo")
            val frame = finder.fetchSemanticsNode().boundsInRoot
            val button = shutter.fetchSemanticsNode().boundsInRoot
            assertEquals(4f/3f,frame.width/frame.height,.01f)
            assertTrue(button.left >= frame.right)
            assertEquals(frame.center.y, button.center.y, 2f)
            Mode.entries.forEach { onNodeWithText(it.caption).assertIsDisplayed() }
            render("landscape-photo")
            shutter.performClick()
            runOnIdle {
                assertEquals(1, shots)
                lens.mode = Mode.VIDEO
                lens.video.graded = true
                lens.lensHasAf = true
            }
            val film = finder.fetchSemanticsNode().boundsInRoot
            assertEquals(16f/9f,film.width/film.height,.01f)
            assertEquals(button,onNodeWithContentDescription("Record video").fetchSemanticsNode().boundsInRoot)
            runOnIdle { lens.view.layout(0,0,film.width.toInt(),film.height.toInt()) }
            finder.performTouchInput { longClick(center) }
            onNodeWithText("AF LOCK").assertIsDisplayed()
            onNodeWithContentDescription("Cinematic grade").assertIsOn()
            onNodeWithContentDescription("Microphone off").assertIsDisplayed()
            render("landscape-video")
            onNodeWithContentDescription("Record video").performClick()
            runOnIdle { assertEquals(2,shots) }
        } finally { runOnUiThread { lens.close() } }
    }

    @Test @Config(qualifiers = "w568dp-h320dp-land-xhdpi")
    fun shortLandscapeKeepsControlsAndSettingsAccessible(): Unit = with(compose) {
        val lens = showCamera()
        try {
            val shutter = onNodeWithContentDescription("Take photo")
            val position = shutter.fetchSemanticsNode().boundsInRoot
            onNodeWithContentDescription("Zoom 2 times").performClick().assertIsSelected()
            runOnIdle { lens.mode = Mode.PORTRAIT }
            onNodeWithContentDescription("Portrait blur").performClick()
            onNodeWithText("Blur ",substring=true).assertIsDisplayed()
            render("landscape-portrait")
            onNodeWithContentDescription("Camera settings").performClick()
            onNodeWithText("Grid").performScrollTo().assertIsDisplayed()
            onNodeWithText("Done").performClick()
            runOnIdle { lens.mode = Mode.PRO; lens.near = 8f; lens.whites = listOf(1,5) }
            onNodeWithText("Focus").performClick()
            onNodeWithText("AF").assertIsDisplayed()
            onNodeWithContentDescription("Switch camera").assertIsDisplayed()
            assertEquals(position,shutter.fetchSemanticsNode().boundsInRoot)
            render("landscape-pro")
            runOnIdle { lens.mode = Mode.VIDEO }
            onNodeWithText("00:00:00").assertIsDisplayed()
            onNodeWithContentDescription("Record video").assertIsDisplayed()
            render("landscape-compact-video")
        } finally { runOnUiThread { lens.close() } }
    }

    @Test @Config(qualifiers = "w840dp-h840dp-xhdpi")
    fun resizeKeepsCameraViewLockAndCountdownAcrossTurns(): Unit = with(compose) {
        val upright = DpSize(380.dp, 800.dp)
        windowSize.value = upright
        val lens = showCamera()
        try {
            val finder = onNodeWithContentDescription("Viewfinder")
            val parent = runOnIdle {
                lens.lensHasAf = true
                lens.setMagnification(2f)
                lens.adjustExposure(2)
                checkNotNull(lens.view.parent)
            }
            finder.performTouchInput { longClick(center) }
            onNodeWithText("AF LOCK").assertIsDisplayed()
            onNodeWithContentDescription("Zoom 2 times").assertIsSelected()
            runOnIdle {
                lens.rotatePreview(android.view.Surface.ROTATION_90)
                windowSize.value = DpSize(800.dp, 380.dp)
            }
            val frame = finder.fetchSemanticsNode().boundsInRoot
            assertEquals(4f/3f,frame.width/frame.height,.01f)
            onNodeWithText("AF LOCK").assertIsDisplayed()
            onNodeWithContentDescription("Zoom 2 times").assertIsSelected()
            onNodeWithContentDescription("Self-timer off").performClick()
            onNodeWithContentDescription("Take photo").performClick()
            runOnIdle {
                lens.rotatePreview(android.view.Surface.ROTATION_270)
                assertEquals(2,lens.ev)
                assertSame(parent,lens.view.parent)
                lens.rotatePreview(android.view.Surface.ROTATION_0)
                windowSize.value = upright
            }
            onNodeWithContentDescription("Cancel timer").assertIsDisplayed()
            mainClock.advanceTimeBy(3300)
            onNodeWithText("AF LOCK").assertIsDisplayed()
            runOnIdle {
                assertSame(parent,lens.view.parent)
                assertEquals(1,shots)
            }
        } finally { runOnUiThread { lens.close() } }
    }

    @Test fun streamFailureLeavesEscapeRoutesButNoShutter(): Unit = with(compose) {
        val lens = showCamera()
        try {
            runOnIdle { lens.camera = null }
            val flip = onNodeWithContentDescription("Switch camera")
            val mode = onNodeWithText("PORTRAIT")
            flip.assertIsNotEnabled()
            mode.assertIsNotEnabled()
            runOnIdle { lens.error = CameraFailure.UNAVAILABLE }
            onNodeWithText("Try again").assertIsEnabled()
            flip.assertIsNotEnabled()
            runOnIdle { lens.error = CameraFailure.STREAM }
            mode.assertIsEnabled()
            onNodeWithContentDescription("Take photo").assertIsNotEnabled()
            flip.assertIsEnabled().performClick()
            runOnIdle {
                assertTrue(lens.front)
                assertNull(activity.volumeShutter)
                lens.busy = true
            }
            mode.assertIsNotEnabled()
            flip.assertIsNotEnabled()
        } finally { runOnUiThread { lens.close() } }
    }

    @Test fun resumeReadsActualZoomAndExposureAndDiscardsQueuedZoom(): Unit = with(compose) {
        val lens = showCamera()
        try {
            runOnIdle {
                lens.adjustExposure(2)
                lens.setMagnification(3f)
                assertEquals(2, lens.ev)
                assertEquals(3f, lens.zoom, .001f)
                lens.pauseCamera()
                lens.syncControls()
                assertEquals(0, lens.ev)
                assertEquals(1f, lens.zoom, .001f)
            }
            onNodeWithContentDescription("Zoom 1 times").assertIsSelected()
        } finally { runOnUiThread { lens.close() } }
    }

    @Test fun oldExposureFailureCannotRevertANewerRequestForTheSameValue(): Unit = with(compose) {
        val requests = mutableListOf<CallbackToFutureAdapter.Completer<Int>>()
        val lens = showCamera()
        try {
            runOnIdle {
                lens.camera = previewCamera(requests)
                for (index in listOf(2,3,2)) lens.adjustExposure(index)
                requests[0].setCancelled()
                requests[1].setCancelled()
            }
            runOnIdle {
                assertEquals(2, lens.ev)
                requests[2].setException(IllegalStateException("cancelled"))
            }
            runOnIdle { assertEquals(0, lens.ev) }
        } finally { runOnUiThread { lens.close() } }
    }

    @Test fun modeSettingsAppearInThePhotoSheet(): Unit = with(compose) {
        val lens = showCamera()
        try {
            onNodeWithContentDescription("Camera settings").performClick()
            onNodeWithText("Luma HDR").assertIsDisplayed()
            onNodeWithText("Motion protection").assertIsDisplayed()
            render("photo-settings", sheet = true)
            onNodeWithText("On").performClick()
            onNodeWithText("Auto Night").assertDoesNotExist()
            onNodeWithText("Auto").performClick()
            onNodeWithText("Auto Night").assertIsOff()
            onNodeWithText("Camera tips").performScrollTo().performClick()
            onNodeWithText("Tap the EV reading", substring = true).performScrollTo().assertIsDisplayed()
            onNodeWithText("Camera tips").performScrollTo().performClick()
            onNodeWithText("Tap the EV reading", substring = true).assertDoesNotExist()
            onNodeWithText("Done").performClick()
        } finally { runOnUiThread { lens.close() } }
    }

    @Test fun focusLockSurvivesExposureAndReleasesOnTapZoomAndPause() = with(compose) {
        val lens = showCamera()
        try {
            val finder = onNodeWithContentDescription("Viewfinder")
            for (mode in listOf(Mode.AUTO,Mode.VIDEO)) {
                runOnIdle {
                    lens.mode = mode
                    lens.zoom = 1f
                    lens.lensHasAf = true
                    lens.video.graded = mode == Mode.VIDEO
                }
                val size = finder.fetchSemanticsNode().size
                runOnIdle { lens.view.layout(0,0,size.width,size.height) }
                finder.performTouchInput { longClick(center) }
                onNodeWithText("AF LOCK").assertIsDisplayed()
                mainClock.advanceTimeBy(7_000)
                render(if (mode == Mode.VIDEO) "focus-video" else "focus-photo")
                // The bottom of the video frame contains the mode strip.
                finder.performTouchInput { swipe(center, Offset(center.x, center.y * .55f)) }
                runOnIdle {
                    assertTrue("AF lock lost in $mode", lens.focusLock?.locked == true)
                    assertTrue("EV drag ignored in $mode", lens.ev > 0)
                }
                render(if (mode == Mode.VIDEO) "exposure-video" else "exposure-photo")
                onNodeWithText(" EV ", substring = true).performClick()
                runOnIdle { assertEquals(0,lens.ev); assertTrue(lens.focusLock?.locked == true) }
                finder.performTouchInput { click(center) }
                onNodeWithText("AF LOCK").assertDoesNotExist()
                finder.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
                onNodeWithText("AF LOCK").assertIsDisplayed()
                if (mode == Mode.AUTO) onNodeWithContentDescription("Zoom 2 times").performClick()
                else runOnIdle { lens.pauseCamera() }
                runOnIdle { assertNull(lens.focusLock); lens.ev = 0 }
            }
        } finally { runOnUiThread { lens.close() } }
    }

    @Test fun pinchAndExposureGesturesAreIndependent() = with(compose) {
        val lens = showCamera()
        try {
            val finder = onNodeWithContentDescription("Viewfinder")
            finder.performTouchInput {
                down(0,center - Offset(60f,0f))
                down(1,center + Offset(60f,0f))
                moveTo(0,center - Offset(120f,0f))
                moveTo(1,center + Offset(120f,0f))
                up(1)
                up(0)
            }
            runOnIdle { assertEquals(2f,lens.zoom,.05f); assertEquals(0,lens.ev) }
            finder.performTouchInput { swipeUp() }
            runOnIdle { assertTrue(lens.ev > 0); assertEquals(2f,lens.zoom,.05f) }
        } finally { runOnUiThread { lens.close() } }
    }

    @Test fun modeStripScrollsOneModeAtATime(): Unit = with(compose) {
        runOnUiThread {
            activity.setContent {
                val mode = remember { mutableStateOf(Mode.AUTO) }
                ModeStrip(mode.value,true) { mode.value = it }
            }
        }
        onNodeWithText("PHOTO").performTouchInput { swipeLeft() }
        onNodeWithText("PORTRAIT").assertIsSelected().performTouchInput { swipeRight() }
        onNodeWithText("PHOTO").assertIsSelected().performTouchInput { swipeRight() }
        onNodeWithText("VIDEO").assertIsSelected().performTouchInput { swipeRight() }
        onNodeWithText("NIGHT").assertIsSelected()
    }

    @Test fun videoSkipsPhotoTimerAndAudioRequiresExplicitOptIn(): Unit = with(compose) {
        val lens = showCamera()
        try {
            onNodeWithContentDescription("Self-timer off").performClick()
            runOnIdle {
                shadowOf(activity.application).grantPermissions(Manifest.permission.RECORD_AUDIO)
                lens.mode = Mode.VIDEO
                lens.video.graded = true
            }
            onNodeWithText("VIDEO").assertIsSelected()
            onNodeWithText("00:00:00").assertIsDisplayed()
            onNodeWithContentDescription("Take photo").assertDoesNotExist()
            onNodeWithContentDescription("Self-timer 3 seconds").assertDoesNotExist()
            onNodeWithContentDescription("Cinematic grade").assertIsOn()
            onNodeWithContentDescription("No videos yet").assertIsNotEnabled()
            onNodeWithContentDescription("Microphone off").assertIsDisplayed()
            render("video")
            onNodeWithContentDescription("Microphone off").performClick()
            runOnIdle { assertTrue(lens.video.audio) }
            onNodeWithContentDescription("Microphone on").performClick()
            onNodeWithContentDescription("Record video").performClick()
            runOnIdle {
                assertFalse(lens.video.audio)
                assertEquals(1,shots)
                activity.volumeShutter?.invoke()
                assertEquals(2,shots)
            }
            onNodeWithContentDescription("Camera settings").performClick()
            onNodeWithText("Histogram").assertDoesNotExist()
            onNodeWithText("Framing coach").assertDoesNotExist()
            render("video-settings", sheet = true)
            onNodeWithText("Grid").performScrollTo().assertIsDisplayed()
            onNodeWithText("Done").performClick()
            runOnIdle { lens.mode = Mode.AUTO }
            onNodeWithContentDescription("Self-timer 3 seconds").assertIsDisplayed()
        } finally {
            runOnUiThread {
                shadowOf(activity.application).denyPermissions(Manifest.permission.RECORD_AUDIO)
                lens.close()
            }
        }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun compactVideoKeepsFullFrameAndCanOpenOneReadOnlyClip() = with(compose) {
        val lens = showCamera()
        try {
            runOnIdle { lens.mode = Mode.VIDEO }
            val frame = onNodeWithContentDescription("Viewfinder").fetchSemanticsNode().boundsInRoot
            assertEquals(9f/16f,frame.width / frame.height,.01f)
            onNodeWithContentDescription("Record video").assertIsDisplayed()
            onNodeWithContentDescription("Cinematic grade").assertIsOff()
            onNodeWithContentDescription("Zoom 2 times").performClick().assertIsSelected()
            onNodeWithContentDescription("Switch camera").assertIsDisplayed()
            render("video-compact")
            runOnIdle {
                val uri = Uri.parse("content://media/external/video/media/42")
                lens.playClip(uri)
                val intent = shadowOf(activity).nextStartedActivity
                assertEquals(Intent.ACTION_VIEW,intent.action)
                assertEquals("video/mp4",intent.type)
                assertEquals(uri,intent.data)
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags)
            }
        } finally { runOnUiThread { lens.close() } }
    }

    @Test fun timecodeRollsOverAtOneHour() {
        assertEquals("00:00:00",videoTimecode(0))
        assertEquals("00:59:59",videoTimecode(3599))
        assertEquals("01:00:00",videoTimecode(3600))
    }

    @Test fun shutterTimerAndVolumeKeysRespectCameraState() = with(compose) {
        val lens = showCamera()
        try {
            onNodeWithText("PHOTO").assertIsDisplayed().assertIsSelected()
            onNodeWithContentDescription("Take photo").assertIsDisplayed()
            render("photo")
            onNodeWithContentDescription("Take photo").performClick()
            runOnIdle {
                activity.onKeyDown(KeyEvent.KEYCODE_VOLUME_UP,KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_VOLUME_UP))
                activity.onKeyUp(KeyEvent.KEYCODE_VOLUME_UP,KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_VOLUME_UP))
                assertEquals(2,shots)
            }
            onNodeWithContentDescription("Self-timer off").performClick()
            onNodeWithContentDescription("Take photo").performClick()
            onNodeWithContentDescription("Camera settings").assertIsNotEnabled()
            onNodeWithContentDescription("Cancel timer").performClick()
            mainClock.advanceTimeBy(3400)
            runOnIdle { assertEquals(2,shots) }
            onNodeWithContentDescription("Take photo").performClick()
            mainClock.advanceTimeBy(3400)
            runOnIdle { assertEquals(3,shots) }
            onNodeWithContentDescription("Take photo").performClick()
            runOnIdle { active.value = false }
            mainClock.advanceTimeBy(3400)
            runOnIdle {
                assertNull(activity.volumeShutter)
                assertTrue(lens.analysisPaused)
                assertEquals(3,shots)
            }
        } finally { runOnUiThread { lens.close() } }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun compactPhoneKeepsShutterFixedAndReleasesKeysForSettings() = with(compose) {
        val lens = showCamera()
        try {
            val shutter = onNodeWithContentDescription("Take photo")
            val start = shutter.assertIsDisplayed().getUnclippedBoundsInRoot()
            onNodeWithContentDescription("Switch camera").assertIsDisplayed()
            onNodeWithContentDescription("Zoom 2 times").performClick().assertIsSelected()
            render("compact")
            runOnIdle { lens.mode = Mode.PORTRAIT }
            onNodeWithContentDescription("Portrait blur").performClick()
            onNodeWithText("Blur ",substring=true).assertIsDisplayed()
            assertEquals(start,shutter.getUnclippedBoundsInRoot())
            render("portrait")
            onNodeWithContentDescription("Camera settings").performClick()
            onNodeWithText("Grid").performScrollTo().assertIsDisplayed()
            runOnIdle {
                assertNull(activity.volumeShutter)
                assertTrue(lens.analysisPaused)
            }
            onNodeWithText("Done").performClick()
            onNodeWithContentDescription("Take photo").assertIsDisplayed()
            runOnIdle {
                assertNotNull(activity.volumeShutter)
                assertFalse(lens.analysisPaused)
            }
        } finally { runOnUiThread { lens.close() } }
    }
}
