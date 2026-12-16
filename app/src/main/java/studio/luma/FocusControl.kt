package studio.luma

import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.MeteringPoint
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

internal data class FocusLock(val x: Float, val y: Float, val locked: Boolean)

internal fun supportsFocusLock(modes: IntArray?, nearest: Float?) =
    modes?.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) == true && (nearest == null || nearest > 0f)

internal fun focusLockAction(point: MeteringPoint) =
    FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF).disableAutoCancel().build()

/** Main thread only. CameraX owns AF mode selection, including resuming continuous AF. */
internal class FocusControl(private val main: Executor, private val message: (String) -> Unit) {
    var state by mutableStateOf<FocusLock?>(null)
        private set
    private val handler = Handler(Looper.getMainLooper())
    private var heldBy: CameraControl? = null
    private var faceMeter: CameraControl? = null
    private val timeout = Runnable { if (state?.locked == false) failed() }

    fun lock(camera: Camera, point: MeteringPoint, x: Float, y: Float) {
        if (state != null) return
        val action = focusLockAction(point)
        // A combined AF/AE action may be accepted on a fixed-focus camera for AE alone.
        if (!runCatching { camera.cameraInfo.isFocusMeteringSupported(action) }.getOrDefault(false)) {
            message("Focus lock unavailable here. Try another point or lens.")
            return
        }
        faceMeter = null
        val control = camera.cameraControl
        heldBy = control
        val pending = FocusLock(x, y, false)
        state = pending
        val future = try {
            control.startFocusAndMetering(action)
        } catch (_: RuntimeException) {
            failed()
            return
        }
        // Allow CameraX's own AF timeout to complete first. Guard stalled camera sessions too.
        handler.postDelayed(timeout, 6_000L)
        future.addListener({
            // The same point may already have been selected again on another camera.
            if (state !== pending) return@addListener
            handler.removeCallbacks(timeout)
            if (runCatching { future.get().isFocusSuccessful }.getOrDefault(false))
                state = pending.copy(locked = true)
            else failed()
        }, main)
    }

    private fun failed() {
        unlock()
        message("Couldn’t lock focus. Try a brighter edge on the subject.")
    }

    fun unlock() {
        handler.removeCallbacks(timeout)
        state = null
        val control = heldBy ?: return
        heldBy = null
        runCatching { control.cancelFocusAndMetering() }
    }

    fun meter(camera: Camera, point: MeteringPoint, manual: Boolean, moving: Boolean) {
        if (state != null || (!manual && moving)) return
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(if (manual && !moving) 4_000L else 1_200L, TimeUnit.MILLISECONDS)
            .build()
        runCatching {
            if (camera.cameraInfo.isFocusMeteringSupported(action)) {
                val control = camera.cameraControl
                control.startFocusAndMetering(action)
                faceMeter = if (manual) null else control
            }
        }
    }

    // A moving subject may already be at another distance. Release only automatic face AF.
    fun resumeTracking() {
        val control = faceMeter ?: return
        faceMeter = null
        runCatching { control.cancelFocusAndMetering() }
    }

    fun reset() {
        unlock()
        resumeTracking()
    }
}
