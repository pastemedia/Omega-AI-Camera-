package studio.luma

import android.annotation.SuppressLint
import android.hardware.camera2.CaptureRequest
import android.os.Looper
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.FocusMeteringResult
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.compose.ui.geometry.Offset
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class FocusControlTest {
    private class LensStub {
        val actions = mutableListOf<FocusMeteringAction>()
        val pending = mutableListOf<CallbackToFutureAdapter.Completer<FocusMeteringResult>>()
        var cancellations = 0
        var supportsAf = true
        var disconnected = false

        private val info = Proxy.newProxyInstance(CameraInfo::class.java.classLoader,
            arrayOf(CameraInfo::class.java)) { _, method, args ->
            check(method.name == "isFocusMeteringSupported")
            val action = args[0] as FocusMeteringAction
            // An AE-only lens would still accept a combined AF/AE action.
            supportsAf || action.meteringPointsAe.isNotEmpty()
        } as CameraInfo

        private val control = Proxy.newProxyInstance(CameraControl::class.java.classLoader,
            arrayOf(CameraControl::class.java)) { _, method, args ->
            when (method.name) {
                "startFocusAndMetering" -> {
                    check(!disconnected)
                    actions.add(args[0] as FocusMeteringAction)
                    CallbackToFutureAdapter.getFuture<FocusMeteringResult> {
                        pending.add(it)
                        "autofocus"
                    }
                }
                "cancelFocusAndMetering" -> {
                    cancellations++
                    check(!disconnected)
                    // Leave earlier replies pending to exercise out-of-order camera callbacks.
                    CallbackToFutureAdapter.getFuture<Void> { it.set(null); "release" }
                }
                else -> error(method.name)
            }
        } as CameraControl

        val camera = Proxy.newProxyInstance(Camera::class.java.classLoader,
            arrayOf(Camera::class.java)) { _, method, _ ->
            when (method.name) {
                "getCameraInfo" -> info
                "getCameraControl" -> control
                else -> error(method.name)
            }
        } as Camera

        // CameraX exposes the result factory to library code only. Use it just for the fake lens.
        @SuppressLint("RestrictedApi")
        fun reply(success: Boolean, index: Int = pending.lastIndex) {
            assertTrue(pending[index].set(FocusMeteringResult.create(success)))
        }
    }

    private val lens = LensStub()
    private val errors = mutableListOf<String>()
    private val focus = FocusControl({ it.run() }) { errors.add(it) }
    private val point = SurfaceOrientedMeteringPointFactory(640f, 480f).createPoint(173f, 255f)
    private val waiting = FocusLock(173f / 640f, 255f / 480f, false)
    private fun lock(target: LensStub = lens) = focus.lock(target.camera, point, waiting.x, waiting.y)
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    @Test fun anOffCenterLockFollowsBothLandscapeTurnsAndAFullRevolution() {
        for (start in 0..3) {
            focus.lock(lens.camera, point, .25f, .125f, start)
            val pending = checkNotNull(focus.state)
            assertEquals(Offset(.125f, .75f), pending.position((start + 1) % 4))
            lens.reply(true)
            val held = checkNotNull(focus.state)
            assertTrue(held.locked)
            assertEquals(Offset(.75f, .875f), held.position((start + 2) % 4))
            assertEquals(Offset(.875f, .25f), held.position((start + 3) % 4))
            assertEquals(Offset(.25f, .125f), held.position(start))
            focus.reset()
        }
        assertEquals(4, lens.actions.size)
    }

    @Test fun fixedFocusAndAeOnlyLensesCannotReportALock() {
        val modes = intArrayOf(CaptureRequest.CONTROL_AF_MODE_AUTO)
        assertTrue(supportsFocusLock(modes, 4f))
        assertTrue(supportsFocusLock(modes, null))
        assertFalse(supportsFocusLock(modes, 0f))
        assertFalse(supportsFocusLock(null, 5f))
        assertFalse(supportsFocusLock(intArrayOf(CaptureRequest.CONTROL_AF_MODE_OFF), 5f))
        lens.supportsAf = false
        lock()
        assertNull(focus.state)
        assertTrue(lens.actions.isEmpty())
        assertEquals(1, errors.size)
    }

    @Test fun onlyConfirmedAfLocksAndHoldsUntilExplicitRelease() {
        lock()
        assertEquals(waiting, focus.state)
        val action = lens.actions.single()
        assertSame(point, action.meteringPointsAf.single())
        assertTrue(action.meteringPointsAe.isEmpty())
        assertTrue(action.meteringPointsAwb.isEmpty())
        assertFalse(action.isAutoCancelEnabled)
        lock()
        focus.meter(lens.camera, point, manual = true, moving = false)
        assertEquals(1, lens.actions.size)
        lens.reply(true)
        advance(30_000)
        focus.meter(lens.camera, point, manual = false, moving = false)
        focus.resumeTracking()
        assertEquals(waiting.copy(locked = true), focus.state)
        assertEquals(1, lens.actions.size)
        assertEquals(0, lens.cancellations)
        focus.reset()
        focus.reset()
        assertNull(focus.state)
        assertEquals(1, lens.cancellations)
        assertTrue(errors.isEmpty())
    }

    @Test fun expiredLockReleasesLensAndIgnoresLateSuccess() {
        lock()
        advance(5_999)
        assertEquals(waiting, focus.state)
        advance(1)
        assertNull(focus.state)
        lens.reply(true)
        assertNull(focus.state)
        assertEquals(1, lens.cancellations)
        assertEquals(1, errors.size)
    }

    @Test fun staleCallbacksAtSamePointCannotConfirmOrCancelNewLock() {
        lock()
        focus.reset()
        lock()
        focus.reset()
        val next = LensStub()
        lock(next)
        lens.reply(true, 0)
        assertEquals(waiting, focus.state)
        next.reply(true)
        lens.reply(false, 1)
        advance(7_000)
        assertEquals(waiting.copy(locked = true), focus.state)
        assertEquals(2, lens.cancellations)
        assertEquals(0, next.cancellations)
        assertTrue(errors.isEmpty())
        focus.reset()
        assertEquals(1, next.cancellations)
        assertNull(focus.state)
    }

    @Test fun missesFailuresAndCameraDisconnectNeverLeaveAPendingLock() {
        lock()
        lens.reply(false)
        assertNull(focus.state)
        lock()
        lens.pending.last().setException(IllegalStateException("camera closed"))
        assertNull(focus.state)
        lock()
        lens.pending.last().setCancelled()
        assertNull(focus.state)
        lens.disconnected = true
        lock()
        assertNull(focus.state)
        advance(7_000)
        assertEquals(4, lens.cancellations)
        assertEquals(4, errors.size)
    }

    @Test fun reframingReleasesTemporaryTapButMotionLeavesItAlone() {
        focus.meter(lens.camera, point, manual = true, moving = false)
        focus.resumeTracking()
        assertEquals(0, lens.cancellations)
        focus.reset()
        focus.reset()
        assertEquals(1, lens.cancellations)
        focus.meter(lens.camera, point, manual = true, moving = true)
        lock()
        lens.reply(true)
        focus.reset()
        assertEquals(2, lens.cancellations)
        assertNull(focus.state)
    }

    @Test fun motionReleasesOnlyAutomaticFaceFocus() {
        focus.meter(lens.camera, point, manual = false, moving = true)
        assertTrue(lens.actions.isEmpty())
        focus.meter(lens.camera, point, manual = false, moving = false)
        assertTrue(lens.actions.single().isAutoCancelEnabled)
        focus.resumeTracking()
        focus.resumeTracking()
        assertEquals(1, lens.cancellations)
        focus.meter(lens.camera, point, manual = false, moving = false)
        focus.meter(lens.camera, point, manual = true, moving = false)
        assertEquals(4_000L, lens.actions.last().autoCancelDurationInMillis)
        focus.resumeTracking()
        focus.meter(lens.camera, point, manual = true, moving = true)
        assertEquals(1_200L, lens.actions.last().autoCancelDurationInMillis)
        focus.resumeTracking()
        assertEquals(1, lens.cancellations)
        focus.meter(lens.camera, point, manual = false, moving = false)
        lock()
        focus.resumeTracking()
        assertEquals(waiting, focus.state)
        lens.reply(true)
        focus.resumeTracking()
        assertEquals(1, lens.cancellations)
        assertEquals(waiting.copy(locked = true), focus.state)
        focus.reset()
        assertEquals(2, lens.cancellations)
    }
}
