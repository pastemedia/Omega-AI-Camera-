@file:Suppress("OPT_IN_USAGE", "DEPRECATION")
package studio.luma

import android.graphics.RectF
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest as R
import android.os.SystemClock
import android.util.Range
import android.widget.Toast
import androidx.camera.camera2.interop.*
import androidx.camera.core.*
import androidx.camera.extensions.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.*
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.*

internal fun softwareCopy(mode: Mode, deviceProcessing: Boolean, enhance: Boolean) =
    !deviceProcessing && mode != Mode.PRO && (mode != Mode.AUTO || enhance)

private val worker = Executors.newSingleThreadExecutor()
val wbNames = mapOf(1 to "Auto", 2 to "Tungsten", 3 to "Fluorescent", 5 to "Daylight", 6 to "Cloudy", 8 to "Shade")

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
class Lens(val activity: MainActivity) {
    val view = PreviewView(activity).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FIT_CENTER
    }
    private val detector = lazy { FaceDetection.getClient(FaceDetectorOptions.Builder().build()) }
    private var sampler: PreviewSampler? = null
    private var bound = emptyArray<UseCase>()
    private var session = 0
    private var sampleGeneration = 0
    private var previousFocus: RectF? = null
    private var focusAfter = 0L
    var analysisPaused = false
        set(value) {
            if (field == value) return
            field = value
            if (value) stopAnalysis()
        }

    private var provider: ProcessCameraProvider? = null
    private var extensions: ExtensionsManager? = null
    private var capture: ImageCapture? = null
    var camera by mutableStateOf<Camera?>(null)
    var mode by mutableStateOf(Mode.AUTO)
    var front by mutableStateOf(false)
    var flipAvailable by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var error by mutableStateOf("")
    var shot by mutableStateOf<Shot?>(null)
    var deviceProcessing by mutableStateOf(false)
        private set
    var deviceNight by mutableStateOf(true)
    var depthEnabled by mutableStateOf(true)
    var denoiseEnabled by mutableStateOf(true)
    val softwareCopyAvailable get() = softwareCopy(mode, deviceProcessing, enhance)
    var rawAvailable by mutableStateOf(false)
        private set
    var rawEnabled by mutableStateOf(false)
    var developDng by mutableStateOf(false)
    var captureStatus by mutableStateOf("")
        private set
    val effect: String get() = when (mode) {
        Mode.AUTO -> when {
            deviceProcessing -> "Device HDR"
            brackets().isNotEmpty() -> "HDR • Hold steady"
            else -> ""
        }
        Mode.NIGHT -> if (deviceProcessing) "Night • Device" else "Night • 3 frames"
        Mode.PORTRAIT -> when {
            deviceProcessing -> "Portrait • Device"
            depthEnabled && blur > 0 -> "Portrait • AI depth"
            else -> "Portrait"
        }
        Mode.PRO -> if (rawAvailable && rawEnabled) "RAW + JPEG" else ""
    }
    val coach = CompositionCoach()
    private val prefs = activity.getSharedPreferences("capture", android.content.Context.MODE_PRIVATE)
    var coaching by mutableStateOf(prefs.getBoolean("coaching", true))
        private set
    var look by mutableStateOf(Look(
        PhotoStyle.entries.getOrNull(prefs.getInt("style", 0)) ?: PhotoStyle.NATURAL,
        prefs.getFloat("intensity", .75f).coerceIn(0f, 1f)
    ))
        private set
    var softwareHdr by mutableStateOf(HdrMode.AUTO)
    var hdr by mutableStateOf(true)

    fun setCoach(enabled: Boolean) {
        coaching = enabled
        coach.reset()
        prefs.edit().putBoolean("coaching", enabled).apply()
    }

    fun chooseLook(value: Look) {
        look = value
        enhance = true
        prefs.edit().putInt("style", value.style.ordinal).putFloat("intensity", value.strength).apply()
        persistCameraSettings()
    }

    private fun brackets(): List<Int> {
        val state = camera?.cameraInfo?.exposureState ?: return emptyList()
        if (mode != Mode.AUTO || deviceProcessing || !enhance || !state.isExposureCompensationSupported)
            return emptyList()
        val range = state.exposureCompensationRange
        return bracketIndices(ev, state.exposureCompensationStep.toFloat(), range.lower..range.upper,
            softwareHdr, scene?.contrast == true, scene?.moving != false, flash)
    }

    var nativeBlur by mutableStateOf(false)
    var extensionAvailable by mutableStateOf(false)
    var blur by mutableFloatStateOf(.58f)
    var flash by mutableStateOf(false)
    var enhance by mutableStateOf(true)
    var ev by mutableIntStateOf(0)
    var zoom by mutableFloatStateOf(1f)
    var iso by mutableIntStateOf(0)
    var shutter by mutableLongStateOf(0)
    var distance by mutableFloatStateOf(-1f)
    var wb by mutableIntStateOf(1)
    var isoRange: Range<Int>? = null
    var speedRange: Range<Long>? = null
    var near = 0f
    var whites = listOf(1)
    var scene by mutableStateOf<Scene?>(null)
    private var previous: IntArray? = null
    private var manualUntil = 0L
    private var nextFace = 0L
    private var detecting = false
    private var fastRange: Range<Int>? = null
    private var fastActive = false
    private var motionUntil = 0L
    private var closed = false
    var face by mutableStateOf<RectF?>(null)
    private val main = activity.mainExecutor
    fun message(text: String) = Toast.makeText(activity,text,Toast.LENGTH_SHORT).show()

    fun open() {
        if (closed || busy || activity.isDestroyed) return
        val id = ++session
        error = ""
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener(ready@{
            if (closed || session != id || activity.isDestroyed) return@ready
            runCatching {
                val p = future.get()
                provider = p
                val rear = p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                flipAvailable = rear && p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                if (!rear) front = true
                val ext = ExtensionsManager.getInstanceAsync(activity,p)
                ext.addListener(loaded@{
                    if (closed || session != id || activity.isDestroyed) return@loaded
                    extensions = runCatching { ext.get() }.getOrNull()
                    bind()
                },main)
            }.onFailure { error = "Camera unavailable" }
        },main)
    }

    fun bind(target: Mode = mode) {
        val p = provider ?: return
        if (busy || closed || activity.isDestroyed) return
        session++
        stopAnalysis()
        manualUntil = 0L
        mode = target
        camera = null
        capture = null
        error = ""
        ev = 0
        flash = false
        iso = 0
        shutter = 0
        distance = -1f
        wb = 1
        val base = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val kind = when (mode) {
            Mode.AUTO -> ExtensionMode.HDR
            Mode.NIGHT -> ExtensionMode.NIGHT
            Mode.PORTRAIT -> ExtensionMode.BOKEH
            Mode.PRO -> ExtensionMode.NONE
        }
        deviceProcessing = false
        rawAvailable = mode == Mode.PRO && runCatching { supportsRaw(p.getCameraInfo(base)) }.getOrDefault(false)
        restoreRawPreference()
        val ext = extensions
        extensionAvailable = kind != ExtensionMode.NONE && runCatching { ext?.isExtensionAvailable(base,kind) == true }.getOrDefault(false)
        val use = extensionAvailable && when (mode) {
            Mode.AUTO -> hdr
            Mode.NIGHT -> deviceNight
            Mode.PORTRAIT -> nativeBlur
            else -> true
        }
        fun start(enabled: Boolean, withAnalysis: Boolean) {
            releaseBinding()
            val selector = if (enabled) ext!!.getExtensionEnabledCameraSelector(base,kind) else base
            val preview = Preview.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3).build()
            preview.setSurfaceProvider(view.surfaceProvider)
            val image = ImageCapture.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .apply {
                    if (rawAvailable && rawEnabled) setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
                    else setJpegQuality(98)
                }.build()
            val inputs = mutableListOf<UseCase>(preview, image)
            if (withAnalysis) {
                sampler = PreviewSampler(front).also { inputs.add(it.useCase) }
            }
            bound = inputs.toTypedArray()
            val cam = p.bindToLifecycle(activity,selector,*bound)
            val info = Camera2CameraInfo.from(cam.cameraInfo)
            fastActive = false
            motionUntil = 0L
            fastRange = if (!enabled && mode == Mode.AUTO)
                info.getCameraCharacteristic(C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                    ?.firstOrNull { it.lower == 30 && it.upper == 30 }
            else null
            val manual = info.getCameraCharacteristic(C.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
            isoRange = if (manual) info.getCameraCharacteristic(C.SENSOR_INFO_SENSITIVITY_RANGE) else null
            speedRange = if (manual) info.getCameraCharacteristic(C.SENSOR_INFO_EXPOSURE_TIME_RANGE) else null
            near = info.getCameraCharacteristic(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            whites = info.getCameraCharacteristic(C.CONTROL_AWB_AVAILABLE_MODES)?.filter { it in wbNames }.orEmpty()
            zoom = cam.cameraInfo.zoomState.value?.zoomRatio ?: 1f
            deviceProcessing = enabled
            camera = cam
            capture = image
        }
        fun bindStreams(enabled: Boolean) {
            val allowAnalysis = if (enabled)
                runCatching { ext?.isImageAnalysisSupported(base,kind) == true }.getOrDefault(false)
            else !(rawAvailable && rawEnabled)
            if (allowAnalysis) {
                try {
                    start(enabled, true)
                    return
                } catch (failure: RuntimeException) {
                    android.util.Log.w("Luma", "Retrying capture without the analysis stream", failure)
                }
            }
            start(enabled, false)
        }
        runCatching { bindStreams(use) }.recoverCatching {
            when {
                use -> extensionAvailable = false
                rawAvailable && rawEnabled -> {
                    rawEnabled = false
                    persistCameraSettings()
                    rawAvailable = false
                    message("RAW unavailable on this lens. Using JPEG.")
                }
                else -> throw it
            }
            bindStreams(false)
        }.onFailure {
            releaseBinding()
            android.util.Log.e("Luma","Binding camera",it)
            error = "Unable to start camera"
        }
    }

    private fun releaseBinding() {
        view.removeCallbacks(applyZoom)
        zoomPending = false
        sampler?.release()
        sampler = null
        if (bound.isNotEmpty()) provider?.unbind(*bound)
        bound = emptyArray()
    }

    private var zoomPending = false
    private val applyZoom = Runnable {
        zoomPending = false
        val cam = camera ?: return@Runnable
        if (!canCapture() || busy) return@Runnable
        val target = zoom
        val ticket = session
        val change = cam.cameraControl.setZoomRatio(target)
        change.addListener({
            if (session == ticket && !closed && zoom == target && runCatching { change.get() }.isFailure)
                zoom = cam.cameraInfo.zoomState.value?.zoomRatio ?: 1f
        }, main)
    }

    fun setMagnification(value: Float) {
        if (closed || busy || !value.isFinite()) return
        val z = camera?.cameraInfo?.zoomState?.value ?: return
        val next = value.coerceIn(z.minZoomRatio,z.maxZoomRatio)
        if (next == zoom) return
        zoom = next
        // Accumulate gesture deltas immediately but submit at most once per frame.
        if (!zoomPending) {
            zoomPending = true
            view.postOnAnimation(applyZoom)
        }
        sampleGeneration++
        face = null
        previousFocus = null
        nextFace = SystemClock.elapsedRealtime() + 400
    }

    fun focus(x: Float,y: Float, manual: Boolean = true) {
        val cam = camera ?: return
        if (busy || closed || view.width == 0 || view.height == 0) return
        if (manual) {
            previousFocus = null
            manualUntil = SystemClock.elapsedRealtime()+6000
            face = null
        }
        val point = view.meteringPointFactory.createPoint(x,y)
        val action = FocusMeteringAction.Builder(point).setAutoCancelDuration(4,TimeUnit.SECONDS).build()
        if (cam.cameraInfo.isFocusMeteringSupported(action)) cam.cameraControl.startFocusAndMetering(action)
    }

    fun applyPro() {
        val cam = camera ?: return
        val options = CaptureRequestOptions.Builder()
        if (iso > 0 && shutter > 0) {
            options.setCaptureRequestOption(R.CONTROL_AE_MODE,R.CONTROL_AE_MODE_OFF)
            options.setCaptureRequestOption(R.SENSOR_SENSITIVITY,iso)
            options.setCaptureRequestOption(R.SENSOR_EXPOSURE_TIME,shutter)
        }
        if (distance >= 0) {
            options.setCaptureRequestOption(R.CONTROL_AF_MODE,R.CONTROL_AF_MODE_OFF)
            options.setCaptureRequestOption(R.LENS_FOCUS_DISTANCE,distance)
        }
        if (wb != 1) options.setCaptureRequestOption(R.CONTROL_AWB_MODE,wb)
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(options.build())
    }

    fun stopAnalysis() {
        sampleGeneration++
        sampler?.cancel()
        face = null
        previousFocus = null
        focusAfter = 0L
        nextFace = 0L
        scene = null
        previous = null
        coach.reset()
        if (fastActive) {
            fastActive = false
            motionUntil = 0L
            camera?.let { Camera2CameraControl.from(it.cameraControl).clearCaptureRequestOptions() }
        }
    }

    private fun canCapture() = !closed && !activity.isDestroyed &&
        activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

    private fun live() = canCapture() && !analysisPaused && !busy &&
        view.previewStreamState.value == PreviewView.StreamState.STREAMING

    fun analyse() {
        if (camera == null || !live() || view.width == 0 || view.height == 0) return
        val ticket = sampleGeneration
        val now = SystemClock.elapsedRealtime()
        val faces = (mode == Mode.AUTO || mode == Mode.PORTRAIT) &&
            !detecting && now >= max(manualUntil, nextFace)
        val stream = sampler
        if (stream != null) {
            stream.request(view, faces) { result ->
                main.execute { acceptSample(ticket, result) }
            }
        } else {
            runCatching { fallbackThumbnail(view, faces) }.getOrNull()?.let { acceptSample(ticket, it) }
        }
    }

    private fun acceptSample(ticket: Int, sample: PreviewSample) {
        val cam = camera
        if (cam == null || ticket != sampleGeneration || !live()) {
            sample.bitmap?.recycle()
            return
        }
        val pixels = sample.pixels
        val current = Scene(pixels, previous)
        scene = current
        if (coaching && (mode == Mode.AUTO || mode == Mode.PORTRAIT)) coach.update(pixels, current, face)
        previous = pixels
        val now = SystemClock.elapsedRealtime()
        // A fixed 30 fps AE range limits long exposures on compatible cameras.
        fastRange?.let { range ->
            if (current.moving) motionUntil = now + 1800
            if (fastActive != (now < motionUntil)) {
                fastActive = now < motionUntil
                val request = CaptureRequestOptions.Builder()
                if (fastActive) request.setCaptureRequestOption(R.CONTROL_AE_TARGET_FPS_RANGE,range)
                Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(request.build())
            }
        }
        if (detecting || now < max(manualUntil, nextFace)) {
            sample.bitmap?.recycle()
            return
        }
        if (sample.nv21 == null && sample.bitmap == null) return
        detecting = true
        nextFace = now + 1600
        try {
            val frame = when {
                sample.nv21 != null -> InputImage.fromByteArray(sample.nv21, FACE_WIDTH, FACE_HEIGHT,
                    0, InputImage.IMAGE_FORMAT_NV21)
                sample.bitmap != null -> InputImage.fromBitmap(sample.bitmap, 0)
                else -> return
            }
            detector.value.process(frame).addOnCompleteListener(main) { task ->
                detecting = false
                sample.bitmap?.recycle()
                if (ticket != sampleGeneration || !live() || now < manualUntil) return@addOnCompleteListener
                val box = if (task.isSuccessful) task.result.maxByOrNull { it.boundingBox.width() }?.boundingBox else null
                face = box?.let {
                    RectF(it.left.toFloat()/FACE_WIDTH, it.top.toFloat()/FACE_HEIGHT,
                        it.right.toFloat()/FACE_WIDTH, it.bottom.toFloat()/FACE_HEIGHT)
                        .takeIf { r -> r.intersect(0f,0f,1f,1f) }
                }
                val currentFace = face
                if (currentFace == null) previousFocus = null
                else if (now >= focusAfter && needsFaceFocus(previousFocus, currentFace)) {
                    previousFocus = currentFace
                    focusAfter = now + 3500
                    focus(currentFace.centerX()*view.width,currentFace.centerY()*view.height,false)
                }
            }
        } catch (e: RuntimeException) {
            sample.bitmap?.recycle()
            detecting = false
            android.util.Log.w("Luma", "Face detection unavailable", e)
        }
    }

    fun shoot(rotation: Int) {
        val image = capture ?: return
        if (busy || !canCapture()) return
        if (zoomPending) {
            view.removeCallbacks(applyZoom)
            applyZoom.run()
        }
        sampleGeneration++
        busy = true
        val selected = mode
        val amount = blur
        val useDepth = depthEnabled
        val useDevice = deviceProcessing
        val chosen = if (enhance && selected != Mode.PRO && look.strength > 0f) look else null
        val useSoftware = softwareCopyAvailable
        val process = chosen != null || useSoftware
        val useDenoise = useSoftware && denoiseEnabled
        image.targetRotation = rotation
        val flashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        if (image.flashMode != flashMode) image.flashMode = flashMode

        fun finish(result: Result<Shot>, failure: String) {
            captureStatus = ""
            busy = false
            if (closed) return
            result.onSuccess { shot = it; message(it.message) }
                .onFailure {
                    android.util.Log.w("Luma",failure,it)
                    message(failure)
                }
        }

        if (image.outputFormat == ImageCapture.OUTPUT_FORMAT_RAW_JPEG) {
            captureStatus = "Saving RAW + JPEG"
            takeRawPair(image, activity, worker, developDng) { result ->
                finish(result, "RAW capture failed. Try again in JPEG.")
                if (result.isFailure && !closed) {
                    rawEnabled = false
                    persistCameraSettings()
                    bind()
                }
            }
            return
        }

        val bracket = brackets()
        val baseEv = ev
        val control = camera?.cameraControl
        val count = if (selected == Mode.NIGHT && !useDevice) 3 else 1 + bracket.size
        val frames = mutableListOf<File>()
        val context = activity.applicationContext
        fun saveFrames() {
            if (bracket.isNotEmpty()) runCatching { control?.setExposureCompensationIndex(baseEv) }
            captureStatus = if (process) "Processing" else "Saving"
            worker.execute {
                val result = runCatching {
                    savePhoto(context, frames.first(), selected, amount, process, frames.drop(1), useDepth,
                        chosen, useDevice, bracket.isNotEmpty(), denoise = useDenoise)
                }
                frames.forEach { it.delete() }
                main.execute { finish(result, "Could not save photo. Check storage.") }
            }
        }

        // Do not rebind or change orientation between frames. A failed extra
        // exposure still leaves a usable first frame for single-shot processing.
        fun captureFrame() {
            val file = File(context.cacheDir, "shot-${System.nanoTime()}.jpg")
            if (count > 1) captureStatus = "Hold steady  ${frames.size + 1} / $count"
            fun failed(error: Throwable) {
                file.delete()
                if (frames.isEmpty()) finish(Result.failure(error), "Capture failed. Try again.")
                else saveFrames()
            }
            val callback = object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    frames.add(file)
                    when {
                        frames.size == count || !canCapture() -> saveFrames()
                        bracket.isEmpty() -> captureFrame()
                        control == null -> saveFrames()
                        else -> {
                            // Wait for the camera to report the requested EV. An
                            // unsupported or stalled change ends the bracket.
                            val change = runCatching {
                                control.setExposureCompensationIndex(bracket[frames.size - 1])
                            }.getOrNull() ?: return saveFrames()
                            val timer = android.os.Handler(android.os.Looper.getMainLooper())
                            var pending = true
                            val timeout = Runnable {
                                if (pending) {
                                    pending = false
                                    saveFrames()
                                }
                            }
                            timer.postDelayed(timeout, 2400)
                            change.addListener({
                                if (pending) {
                                    pending = false
                                    timer.removeCallbacks(timeout)
                                    if (canCapture() && runCatching { change.get() }.isSuccess) captureFrame()
                                    else saveFrames()
                                }
                            }, main)
                        }
                    }
                }
                override fun onError(exception: ImageCaptureException) = failed(exception)
            }
            try {
                image.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), main, callback)
            } catch (e: RuntimeException) {
                failed(e)
            }
        }
        captureFrame()
    }
    fun close() {
        if (closed) return
        closed = true
        session++
        stopAnalysis()
        releaseBinding()
        capture = null
        camera = null
        worker.execute { Retouch.release() }
        if (detector.isInitialized()) detector.value.close()
    }
}


internal fun needsFaceFocus(old: RectF?, current: RectF): Boolean =
    old == null || abs(current.centerX() - old.centerX()) > .10f ||
        abs(current.centerY() - old.centerY()) > .10f ||
        abs(current.width() - old.width()) > old.width() * .30f
