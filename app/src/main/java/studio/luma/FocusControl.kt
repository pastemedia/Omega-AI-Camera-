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
import androidx.compose.ui.geometry.Offset
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** Normalized preview coordinates at the time of the hold. Never restart AF on a turn. */
internal data class FocusLock(val x: Float, val y: Float, val locked: Boolean, val rotation: Int = 0) {
    fun position(displayRotation: Int): Offset = when ((displayRotation - rotation + 4) % 4) {
        1 -> Offset(y, 1f - x)
        2 -> Offset(1f - x, 1f - y)
        3 -> Offset(1f - y, x)
        else -> Offset(x, y)
    }
}

internal fun supportsFocusLock(modes: IntArray?, nearest: Float?) =
    modes?.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) == true && (nearest == null || nearest > 0f)

internal fun focusLockAction(point: MeteringPoint) =
    FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF).disableAutoCancel().build()

/** Main thread only. CameraX owns AF mode selection, including resuming continuous AF. */
internal class FocusControl(private val main: Executor, private val message: (String) -> Unit) {
    var state by mutableStateOf<FocusLock?>(null)
        private set
    private val handler = Handler(Looper.getMainLooper())
    private var active: CameraControl? = null
    private var automatic = false
    private val timeout = Runnable { if (state?.locked == false) failed() }

    fun lock(camera: Camera, point: MeteringPoint, x: Float, y: Float, rotation: Int = 0) {
        if (state != null) return
        val action = focusLockAction(point)
        // A combined AF/AE action may be accepted on a fixed-focus camera for AE alone.
        if (!runCatching { camera.cameraInfo.isFocusMeteringSupported(action) }.getOrDefault(false)) {
            message("Focus lock unavailable here. Try another point or lens.")
            return
        }
        automatic = false
        val control = camera.cameraControl
        active = control
        val pending = FocusLock(x, y, false, rotation)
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
        reset()
        message("Couldn’t lock focus. Try a brighter edge on the subject.")
    }

    fun reset() {
        handler.removeCallbacks(timeout)
        state = null
        automatic = false
        val control = active ?: return
        active = null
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
                active = control
                automatic = !manual
            }
        }
    }

    // A moving subject may already be at another distance. Release only automatic face AF.
    fun resumeTracking() {
        if (automatic) reset()
    }
}
