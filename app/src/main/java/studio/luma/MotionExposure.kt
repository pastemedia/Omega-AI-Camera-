package studio.luma

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest as R
import android.hardware.camera2.CaptureResult as ResultKey
import android.hardware.camera2.TotalCaptureResult
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Executor
import kotlin.math.ceil
import kotlin.math.roundToInt

/** A gyro event is current evidence of motion even between usable preview frames. */
internal fun SceneEvidence.withShake(shaking: Boolean) = if (!shaking) this else copy(
    fresh = true, motion = true, steady = false, dark = false, contrast = false,
    spacing = null, meterAdvice = 0
)

internal data class MeteredExposure(val timeNs: Long, val iso: Int, val atMs: Long)
internal data class MotionShutter(val timeNs: Long, val iso: Int)

/** Match the measured exposure product within the hardware limits and a two-stop noise budget. */
internal fun shorterExposure(
    measured: MeteredExposure?, now: Long, speeds: Range<Long>?, sensitivities: Range<Int>?,
    zoom: Float, shaking: Boolean
): MotionShutter? {
    val ae = measured ?: return null
    if (speeds == null || sensitivities == null || now - ae.atMs !in 0L..250L) return null
    if (ae.timeNs !in 1L..100_000_000L || !speeds.contains(ae.timeNs) ||
        ae.iso !in 1..1599 || !sensitivities.contains(ae.iso)) return null
    val maxIso = minOf(ae.iso * 4, sensitivities.upper, 1600)
    val targetNs = if (shaking || zoom >= 2f) 4_000_000L else 8_000_000L
    val product = ae.timeNs.toDouble() * ae.iso
    val time = maxOf(targetNs, speeds.lower, ceil(product / maxIso).toLong())
    // A tiny change does not justify an extra camera request or the additional noise.
    if (time > ae.timeNs * .8) return null
    return MotionShutter(time, (product / time).roundToInt().coerceAtMost(maxIso))
}

// Only REALTIME sensor timestamps share the elapsedRealtime clock. A queued
// callback must not give an old measurement another 250 ms of validity.
internal fun meterTimeMs(realtime: Boolean, sensorNs: Long?, receivedMs: Long): Long? {
    if (!realtime) return receivedMs
    if (sensorNs == null || sensorNs <= 0L) return null
    return (sensorNs / 1_000_000L).takeIf { it <= receivedMs }
}

/** One per binding. Consume only settled automatic preview results, never a prior manual shot. */
internal class MotionMeter : CameraCaptureSession.CaptureCallback() {
    @Volatile var realtime: Boolean? = null
    @Volatile var reading: MeteredExposure? = null
        private set

    override fun onCaptureCompleted(session: CameraCaptureSession, request: R, result: TotalCaptureResult) {
        val time = result[ResultKey.SENSOR_EXPOSURE_TIME]
        val iso = result[ResultKey.SENSOR_SENSITIVITY]
        val measuredAt = meterTimeMs(realtime ?: return, result[ResultKey.SENSOR_TIMESTAMP], SystemClock.elapsedRealtime())
        reading = if (time != null && iso != null && measuredAt != null &&
            result[ResultKey.CONTROL_CAPTURE_INTENT] == R.CONTROL_CAPTURE_INTENT_PREVIEW &&
            result[ResultKey.CONTROL_AE_MODE] == R.CONTROL_AE_MODE_ON &&
            result[ResultKey.CONTROL_AE_STATE] == ResultKey.CONTROL_AE_STATE_CONVERGED &&
            (result[ResultKey.CONTROL_AE_EXPOSURE_COMPENSATION] ?: 0) == 0 &&
            (result[ResultKey.CONTROL_POST_RAW_SENSITIVITY_BOOST] ?: 100) == 100)
            MeteredExposure(time, iso, measuredAt) else null
    }
}

/** Bound the shutter delay. A failed or late interop update must never cause two captures. */
internal class ShutterGate(private val executor: Executor) {
    private val handler = Handler(Looper.getMainLooper())
    private var pending: ((Boolean) -> Unit)? = null
    private val timeout = Runnable { pending?.invoke(false) }

    fun await(update: ListenableFuture<Void>, complete: (Boolean) -> Unit) {
        check(pending == null)
        val finish = { applied: Boolean ->
            handler.removeCallbacks(timeout)
            pending = null
            complete(applied)
        }
        pending = finish
        handler.postDelayed(timeout, 250L)
        update.addListener({
            if (pending === finish) finish(runCatching { update.get() }.isSuccess)
        }, executor)
    }

    fun cancel() { pending?.invoke(false) }
}

/** The only writer of Camera2 options during a standard Photo or Portrait session. */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
internal class PhotoMotion(camera: Camera, info: Camera2CameraInfo, val meter: MotionMeter, main: Executor) {
    private val control = Camera2CameraControl.from(camera.cameraControl)
    private val gate = ShutterGate(main)
    private val optical = info.getCameraCharacteristic(C.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        ?.contains(R.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
    private val range = info.getCameraCharacteristic(C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        ?.firstOrNull { it.lower == 30 && it.upper == 30 }
    val fastRange get() = range != null
    private var fast = false
    private var manual = false

    init {
        meter.realtime = info.getCameraCharacteristic(C.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            C.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        if (optical) submit(null)
    }

    private fun submit(shutter: MotionShutter?): ListenableFuture<Void>? = try {
        val options = CaptureRequestOptions.Builder()
        if (optical) options.setCaptureRequestOption(R.LENS_OPTICAL_STABILIZATION_MODE,
            R.LENS_OPTICAL_STABILIZATION_MODE_ON)
        if (shutter != null) {
            options.setCaptureRequestOption(R.CONTROL_AE_MODE, R.CONTROL_AE_MODE_OFF)
            options.setCaptureRequestOption(R.SENSOR_EXPOSURE_TIME, shutter.timeNs)
            options.setCaptureRequestOption(R.SENSOR_SENSITIVITY, shutter.iso)
        } else if (fast && range != null) options.setCaptureRequestOption(R.CONTROL_AE_TARGET_FPS_RANGE,range)
        control.setCaptureRequestOptions(options.build())
    } catch (_: RuntimeException) { null }

    fun followMotion(active: Boolean) {
        if (manual || range == null || active == fast) return
        fast = active
        submit(null)
    }

    fun prepare(shutter: MotionShutter, ready: (Boolean) -> Unit) {
        manual = true
        val update = submit(shutter)
        if (update == null) {
            restore()
            ready(false)
        } else gate.await(update) { applied ->
            if (!applied) restore()
            ready(applied)
        }
    }

    fun restore() {
        if (!manual) return
        manual = false
        submit(null)
    }

    fun pause() {
        fast = false
        gate.cancel()
        restore()
        submit(null)
    }

    fun close() {
        gate.cancel()
        manual = false
        runCatching { control.clearCaptureRequestOptions() }
    }
}
