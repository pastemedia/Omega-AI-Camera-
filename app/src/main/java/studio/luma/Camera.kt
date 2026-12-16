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
import kotlin.math.*

private val worker = Executors.newSingleThreadExecutor()

// ImageCapture and VideoCapture keep the target chosen at shutter time.
internal fun rotatePreviewStreams(streams: Array<out UseCase>, rotation: Int) {
    for (stream in streams) when (stream) {
        is Preview -> stream.targetRotation = rotation
        is ImageAnalysis -> stream.targetRotation = rotation
    }
}

internal enum class CameraFailure(val message: String) {
    UNAVAILABLE("Camera unavailable"),
    STREAM("Unable to start this camera")
}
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
    internal var displayRotation by mutableIntStateOf(activity.window.decorView.display?.rotation ?: android.view.Surface.ROTATION_0)
        private set
    private var session = 0
    private var sampleGeneration = 0
    private var previousFocus: RectF? = null
    private var focusAfter = 0L
    var analysisPaused = false
        set(value) {
            if (field == value) return
            field = value
            if (value) stopAnalysis()
            monitorShake()
        }

    private var provider: ProcessCameraProvider? = null
    private var extensions: ExtensionsManager? = null
    private var capture: ImageCapture? = null
    internal val video = VideoSession(activity, ::message)
    private var cinemaEffect: CinemaEffect? = null
    private var cancelVideoWatch: (() -> Unit)? = null
    private var preferCinema = true
    var camera by mutableStateOf<Camera?>(null)
    var mode by mutableStateOf(Mode.AUTO)
    var front by mutableStateOf(false)
    var flipAvailable by mutableStateOf(false)
    var busy by mutableStateOf(false)
    internal var error by mutableStateOf<CameraFailure?>(null)
    var shot by mutableStateOf<Shot?>(null)
    var deviceProcessing by mutableStateOf(false)
        private set
    var autoNight by mutableStateOf(false)
    var deviceNight by mutableStateOf(true)
    var depthEnabled by mutableStateOf(true)
    var denoiseEnabled by mutableStateOf(true)
    var softLight by mutableStateOf(true)
    var motionProtection by mutableStateOf(true)
    val softwareCopyAvailable get() = softwareCopy(mode, deviceProcessing, enhance)
    var rawAvailable by mutableStateOf(false)
        private set
    var rawEnabled by mutableStateOf(false)
    var developDng by mutableStateOf(false)
    var captureStatus by mutableStateOf("")
        private set
    private val history = SceneHistory()
    private var meterModel: MeterModel? = null
    private var bracketModel: BracketModel? = null
    private val depthBudget by lazy { depthFits(activity) }
    private var evidence by mutableStateOf(SceneEvidence())
    private var tapPriority by mutableStateOf(false)

    // Cache the graph across viewfinder recompositions. At shutter release we
    // check freshness again, even if no new frame has arrived to redraw the UI.
    internal val previewPlan by derivedStateOf { plan(evidence.withShake(shaking), tapPriority) }

    private fun plan(scene: SceneEvidence, manual: Boolean): CapturePlan {
        val state = camera?.cameraInfo?.exposureState?.takeIf { it.isExposureCompensationSupported }
        return CapturePlan.evaluate(CaptureInputs(
            mode = mode, scene = scene, device = deviceProcessing, flash = flash,
            rawBound = capture?.outputFormat == ImageCapture.OUTPUT_FORMAT_RAW_JPEG,
            develop = developDng, enhance = enhance, hdr = softwareHdr, baseEv = ev,
            evStep = state?.exposureCompensationStep?.toFloat() ?: 0f,
            evRange = state?.exposureCompensationRange?.let { it.lower..it.upper } ?: IntRange.EMPTY,
            autoNight = autoNight, blur = blur, depth = depthEnabled, depthBudget = depthBudget,
            denoise = denoiseEnabled, softLight = softLight, look = look, coaching = coaching,
            tapPriority = manual || focusLock != null, focusLocked = focusLock?.locked == true,
            supportsFastAe = photoMotion?.fastRange == true,
            supportsMotionShutter = photoMotion != null && isoRange != null && speedRange != null
        ))
    }
    val coach = CompositionCoach()
    private val prefs = activity.getSharedPreferences("capture", android.content.Context.MODE_PRIVATE)
    var coaching by mutableStateOf(prefs.getBoolean("coaching", true))
        private set
    var look by mutableStateOf(Look.restore(prefs))
        private set
    var softwareHdr by mutableStateOf(HdrMode.AUTO)
    var hdr by mutableStateOf(true)

    fun setCoach(enabled: Boolean) {
        coaching = enabled
        coach.reset()
        prefs.edit().putBoolean("coaching", enabled).apply()
    }

    fun chooseLook(value: Look) {
        look = value.normalized()
        if (look.hasEdits) enhance = true
        look.save(prefs)
        persistCameraSettings()
    }

    fun chooseSoftLight(enabled: Boolean) {
        if (busy || closed || video.active || softLight == enabled) return
        softLight = enabled
        persistCameraSettings()
        if (mode == Mode.VIDEO && video.graded) bind()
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
    private var photoMotion: PhotoMotion? = null
    private var shaking by mutableStateOf(false)
    private var zoomChangedAt = -1_000L
    private var closed = false
    var face by mutableStateOf<RectF?>(null)
    private val main = activity.mainExecutor
    private val autofocus = FocusControl(main, ::message)
    internal val focusLock get() = autofocus.state
    internal var lensHasAf by mutableStateOf(false)
    internal val canLockFocus get() = lensHasAf && distance < 0f
    private var cancelCameraWatch: (() -> Unit)? = null
    private val shake = ShakeMonitor(activity) { moving ->
        shaking = moving
        if (!busy && !analysisPaused && !closed && camera != null) {
            val now = SystemClock.elapsedRealtime()
            if (moving) {
                history.recordMotion(now)
                resumeTracking()
            }
            evidence = history.snapshot(now)
            photoMotion?.followMotion(previewPlan[Skill.MOTION])
        }
    }

    private fun monitorShake() {
        if (!analysisPaused && canCapture() && photoMotion != null) shake.start() else shake.stop()
    }

    // Rotate the live stream without unbinding the camera, interrupting a burst
    // or changing the orientation chosen at the beginning of a video.
    internal fun rotatePreview(rotation: Int) {
        if (closed || rotation == displayRotation) return
        displayRotation = rotation
        stopAnalysis()
        autofocus.resumeTracking()
        rotatePreviewStreams(bound, rotation)
    }

    internal fun pauseCamera() {
        analysisPaused = true
        cancelControlChanges()
        resetFocus()
        photoMotion?.pause()
        video.stop()
    }

    // CameraX resets zoom and exposure when a camera becomes inactive. A brief
    // interruption can leave both unchanged, so read back the actual controls.
    internal fun syncControls() {
        val info = camera?.cameraInfo ?: return
        if (closed || busy) return
        if (!zoomPending) zoom = info.zoomState.value?.zoomRatio ?: 1f
        ev = info.exposureState.exposureCompensationIndex
    }

    init {
        val app = activity.applicationContext
        worker.execute {
            val meter = MeterModel.load(app)
            val bracket = BracketModel.load(app)
            main.execute {
                if (!closed) {
                    meterModel = meter
                    bracketModel = bracket
                }
            }
        }
    }
    fun message(text: String) = Toast.makeText(activity,text,Toast.LENGTH_SHORT).show()

    fun open() {
        if (closed || busy || video.active || activity.isDestroyed) return
        val id = ++session
        error = null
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
            }.onFailure { error = CameraFailure.UNAVAILABLE }
        },main)
    }

    fun bind(target: Mode = mode, steadyVideo: Boolean = true) {
        val p = provider ?: return
        if (busy || video.active || closed || activity.isDestroyed) return
        session++
        stopAnalysis()
        // CameraX can retain per-lens interop options across use case changes.
        // Never carry a Pro shutter time, manual focus or WB into a recording.
        if (mode == Mode.PRO) {
            camera?.let { Camera2CameraControl.from(it.cameraControl).clearCaptureRequestOptions() }
        }
        mode = target
        camera = null
        capture = null
        error = null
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
            Mode.PRO, Mode.VIDEO -> ExtensionMode.NONE
        }
        deviceProcessing = false
        rawAvailable = mode == Mode.PRO && runCatching { supportsRaw(p.getCameraInfo(base)) }.getOrDefault(false)
        restoreRawPreference()
        val ext = extensions
        extensionAvailable = kind != ExtensionMode.NONE && runCatching { ext?.isExtensionAvailable(base,kind) == true }.getOrDefault(false)
        if (mode == Mode.VIDEO) {
            bindRecording(p, base, steadyVideo)
            return
        }
        val use = extensionAvailable && when (mode) {
            Mode.AUTO -> hdr
            Mode.NIGHT -> deviceNight
            Mode.PORTRAIT -> nativeBlur
            else -> true
        }
        val protect = motionProtection && (mode == Mode.AUTO || mode == Mode.PORTRAIT)
        fun start(enabled: Boolean, withAnalysis: Boolean, withMotion: Boolean) {
            releaseBinding()
            val selector = if (enabled) ext!!.getExtensionEnabledCameraSelector(base,kind) else base
            val builder = Preview.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .setTargetRotation(displayRotation)
            val meter = if (withMotion)
                MotionMeter().also { Camera2Interop.Extender(builder).setSessionCaptureCallback(it) }
                else null
            val preview = builder.build()
            preview.setSurfaceProvider(view.surfaceProvider)
            val image = ImageCapture.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .apply {
                    if (rawAvailable && rawEnabled) setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
                    else setJpegQuality(98)
                }.build()
            val inputs = mutableListOf<UseCase>(preview, image)
            if (withAnalysis) {
                sampler = PreviewSampler(front).also {
                    it.useCase.targetRotation = displayRotation
                    inputs.add(it.useCase)
                }
            }
            bound = inputs.toTypedArray()
            val cam = p.bindToLifecycle(activity,selector,*bound)
            val info = Camera2CameraInfo.from(cam.cameraInfo)
            photoMotion = meter?.let { PhotoMotion(cam, info, it, main) }
            val manual = info.getCameraCharacteristic(C.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
            isoRange = if (manual) info.getCameraCharacteristic(C.SENSOR_INFO_SENSITIVITY_RANGE) else null
            speedRange = if (manual) info.getCameraCharacteristic(C.SENSOR_INFO_EXPOSURE_TIME_RANGE) else null
            near = info.getCameraCharacteristic(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            whites = info.getCameraCharacteristic(C.CONTROL_AWB_AVAILABLE_MODES)?.filter { it in wbNames }.orEmpty()
            deviceProcessing = enabled
            camera = cam
            capture = image
            watchCamera(cam)
            monitorShake()
        }
        fun bindStreams(enabled: Boolean, withMotion: Boolean = !enabled && protect) {
            val allowAnalysis = if (enabled)
                runCatching { ext?.isImageAnalysisSupported(base,kind) == true }.getOrDefault(false)
            else !(rawAvailable && rawEnabled)
            if (allowAnalysis) {
                try {
                    start(enabled, true, withMotion)
                    return
                } catch (failure: RuntimeException) {
                    android.util.Log.w("Luma", "Retrying capture without the analysis stream", failure)
                }
            }
            start(enabled, false, withMotion)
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
        }.recoverCatching { failure ->
            if (!protect) throw failure
            android.util.Log.w("Luma", "Retrying without motion controls", failure)
            bindStreams(false, withMotion = false)
            message("Motion protection unavailable. Using automatic exposure.")
        }.onFailure {
            releaseBinding()
            camera = null
            capture = null
            android.util.Log.e("Luma","Binding camera",it)
            error = CameraFailure.STREAM
        }
    }

    internal fun bindVideo(graded: Boolean, steady: Boolean = true) {
        if (mode != Mode.VIDEO || video.active) return
        preferCinema = graded
        bind(steadyVideo = steady)
    }

    private fun bindRecording(p: ProcessCameraProvider, selector: CameraSelector, steadyVideo: Boolean) {
        val ticket = session
        var recovering = false
        val grade = if (preferCinema) CinemaGrade.load(activity) else null
        val softModel = if (grade != null && softLight) SoftModel.load(activity) else null
        fun recover(graded: Boolean, failure: Throwable?, retryPlain: Boolean = false) {
            if (recovering || closed || ticket != session) return
            recovering = true
            android.util.Log.w("Luma", "Video stream unavailable", failure)
            video.stopThen {
                if (!closed && ticket == session) {
                    if (retryPlain) {
                        message("Retrying video with automatic camera settings.")
                        bindVideo(graded, steady = false)
                    } else if (graded) {
                        message("Cinema unavailable. Switching to standard video.")
                        bindVideo(false)
                    } else {
                        message("Video unavailable on this camera. Returning to Photo.")
                        bind(Mode.AUTO)
                    }
                }
            }
        }
        fun start(grade: CinemaGrade?, steady: Boolean) {
            releaseBinding()
            val info = p.getCameraInfo(selector)
            val preview = video.buildPreview(info, steady)
            preview.targetRotation = displayRotation
            preview.setSurfaceProvider(view.surfaceProvider)
            val recorder = video.build(info, cinematic = grade != null, steady = steady)
            bound = arrayOf(preview, recorder)
            val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(recorder)
            if (grade != null) {
                // An old effect can report a surface error after a lens switch or a retry.
                lateinit var effect: CinemaEffect
                effect = CinemaEffect(grade, softModel?.let(::SoftVideo)) { failure ->
                    if (cinemaEffect === effect) recover(true, failure)
                }
                cinemaEffect = effect
                group.addEffect(effect.effect)
            }
            val cam = p.bindToLifecycle(activity, selector, group.build())
            video.bound(preview)
            video.graded = grade != null
            camera = cam
            watchCamera(cam)
            // Session configuration can fail after bindToLifecycle returns. Leave
            // recoverable camera access errors to CameraX's own reopen policy.
            val state = cam.cameraInfo.cameraState
            val watcher = androidx.lifecycle.Observer<CameraState> { value ->
                if (value.error?.code == CameraState.ERROR_STREAM_CONFIG) main.execute {
                    val error = state.value?.error
                    if (camera === cam && error?.code == CameraState.ERROR_STREAM_CONFIG) {
                        recover(grade != null, error.cause, retryPlain = steady)
                    }
                }
            }
            cancelVideoWatch = { state.removeObserver(watcher) }
            state.observe(activity, watcher)
        }
        runCatching {
            try {
                start(grade, steadyVideo)
            } catch (e: RuntimeException) {
                if (!steadyVideo) throw e
                android.util.Log.w("Luma", "Retrying video with automatic frame rate", e)
                start(grade?.fresh(), false)
            }
        }.recoverCatching {
            if (grade == null) throw it
            android.util.Log.w("Luma", "Retrying without Cinema", it)
            start(null, false)
        }.onSuccess {
            if (preferCinema && !video.graded) message("Cinema unavailable. Using standard video.")
            else if (video.graded && softLight && softModel == null)
                message("Soft light unavailable. Using the regular Cinema look.")
        }.onFailure {
            android.util.Log.w("Luma", "Recording unavailable on this camera", it)
            releaseBinding()
            camera = null
            message("Video unavailable on this camera. Returning to Photo.")
            bind(Mode.AUTO)
        }
    }

    private fun releaseBinding() {
        cancelCameraWatch?.invoke()
        cancelCameraWatch = null
        lensHasAf = false
        resetFocus()
        val motion = photoMotion
        photoMotion = null
        motion?.close()
        shake.stop()
        cancelVideoWatch?.invoke()
        cancelVideoWatch = null
        cancelControlChanges()
        sampler?.release()
        sampler = null
        if (bound.isNotEmpty()) provider?.unbind(*bound)
        bound = emptyArray()
        cinemaEffect?.close()
        cinemaEffect = null
        video.reset()
    }

    private var zoomRequest = 0L
    private var exposureRequest = 0L
    private var zoomPending = false

    private fun cancelControlChanges() {
        view.removeCallbacks(applyZoom)
        zoomPending = false
        zoomRequest++
        exposureRequest++
    }

    internal fun adjustExposure(index: Int) {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (closed || busy || iso != 0 || !state.isExposureCompensationSupported) return
        val next = state.exposureCompensationRange.clamp(index)
        if (ev == next) return
        val request = ++exposureRequest
        reframeVideo()
        ev = next
        val change = cam.cameraControl.setExposureCompensationIndex(next)
        change.addListener({
            if (request == exposureRequest && runCatching { change.get() }.isFailure)
                ev = cam.cameraInfo.exposureState.exposureCompensationIndex
        }, main)
    }

    private val applyZoom = Runnable {
        zoomPending = false
        val cam = camera ?: return@Runnable
        if (!canCapture() || busy) return@Runnable
        val target = zoom
        val request = zoomRequest
        reframeVideo()
        val change = cam.cameraControl.setZoomRatio(target)
        change.addListener({
            if (request == zoomRequest && runCatching { change.get() }.isFailure)
                zoom = cam.cameraInfo.zoomState.value?.zoomRatio ?: 1f
        }, main)
    }

    internal fun reframeVideo() {
        cinemaEffect?.reframe()
    }

    fun setMagnification(value: Float) {
        if (closed || busy || !value.isFinite()) return
        val z = camera?.cameraInfo?.zoomState?.value ?: return
        val next = value.coerceIn(z.minZoomRatio,z.maxZoomRatio)
        if (next == zoom) return
        // Zoom can switch physical lenses and invalidate the held distance.
        resetFocus()
        zoomRequest++
        zoomChangedAt = SystemClock.elapsedRealtime()
        zoom = next
        // Accumulate gesture deltas immediately but submit at most once per frame.
        if (!zoomPending) {
            zoomPending = true
            view.postOnAnimation(applyZoom)
        }
        stopAnalysis()
        nextFace = SystemClock.elapsedRealtime() + 400
    }

    private fun watchCamera(cam: Camera) {
        syncControls()
        lensHasAf = runCatching {
            val info = Camera2CameraInfo.from(cam.cameraInfo)
            val centre = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(.5f, .5f)
            supportsFocusLock(info.getCameraCharacteristic(C.CONTROL_AF_AVAILABLE_MODES),
                info.getCameraCharacteristic(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE)) &&
                cam.cameraInfo.isFocusMeteringSupported(focusLockAction(centre))
        }.getOrDefault(false)
        val state = cam.cameraInfo.cameraState
        val ticket = session
        val observer = androidx.lifecycle.Observer<CameraState> { value ->
            if (value.type == CameraState.Type.OPEN && value.error == null) syncControls()
            else resetFocus()
            // A successful bind can still fail during asynchronous configuration.
            // Video owns its fallback sequence. Leave transient access errors to CameraX.
            if (mode != Mode.VIDEO && value.error?.code == CameraState.ERROR_STREAM_CONFIG) main.execute {
                if (ticket == session && camera === cam && !closed &&
                    state.value?.error?.code == CameraState.ERROR_STREAM_CONFIG) {
                    stopAnalysis()
                    releaseBinding()
                    camera = null
                    capture = null
                    error = CameraFailure.STREAM
                }
            }
        }
        cancelCameraWatch = { state.removeObserver(observer) }
        state.observe(activity, observer)
    }

    internal fun lockFocus(x: Float, y: Float) {
        val cam = camera ?: return
        if (busy || !canCapture() || focusLock != null || analysisPaused) return
        if (!canLockFocus) {
            message(if (distance >= 0f) "Reset manual focus to lock autofocus."
                else "Focus lock unavailable on this lens or mode.")
            return
        }
        if (x !in 0f..view.width.toFloat() || y !in 0f..view.height.toFloat() ||
            view.width == 0 || view.height == 0) return
        val point = view.meteringPointFactory.createPoint(x,y)
        autofocus.lock(cam, point, x / view.width, y / view.height, displayRotation)
        if (focusLock != null) {
            reframeVideo()
            previousFocus = null
            face = null
            manualUntil = 0L
            tapPriority = false
        }
    }

    internal fun unlockFocus() {
        if (focusLock == null) return
        resetFocus()
        focusAfter = SystemClock.elapsedRealtime() + 1_200L
    }

    private fun resetFocus() {
        autofocus.reset()
        manualUntil = 0L
        tapPriority = false
        previousFocus = null
    }

    private fun resumeTracking() {
        autofocus.resumeTracking()
        previousFocus = null
        coach.reset()
    }

    fun focus(x: Float,y: Float, manual: Boolean = true) {
        val cam = camera ?: return
        if (busy || closed || focusLock != null || distance >= 0f || view.width == 0 || view.height == 0) return
        if (manual) {
            reframeVideo()
            previousFocus = null
            manualUntil = SystemClock.elapsedRealtime()+6000
            tapPriority = true
            face = null
        }
        val point = view.meteringPointFactory.createPoint(x,y)
        autofocus.meter(cam, point, manual, shaking || evidence.motion || mode == Mode.VIDEO)
    }

    fun applyPro() {
        val cam = camera ?: return
        if (distance >= 0f) resetFocus()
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
        history.reset()
        evidence = SceneEvidence()
        face = null
        previousFocus = null
        focusAfter = 0L
        nextFace = 0L
        scene = null
        previous = null
        coach.reset()
        if (!busy) photoMotion?.followMotion(false)
    }

    private fun canCapture() = !closed && !activity.isDestroyed &&
        activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

    private fun live() = canCapture() && !analysisPaused && !busy &&
        view.previewStreamState.value == PreviewView.StreamState.STREAMING

    /** Check the small Y-plane sample between full analyses without accelerating burst decisions. */
    internal fun checkMotion() {
        val stream = sampler ?: return
        if (photoMotion == null || !live() || view.width == 0 || view.height == 0) return
        val requested = SystemClock.elapsedRealtime()
        val reference = previous?.takeIf { history.snapshot(requested).fresh } ?: return
        val ticket = sampleGeneration
        stream.request(view, faces = false, motionOnly = true) { sample ->
            val change = Scene(sample.pixels, reference)
            if (change.moving) main.execute {
                val now = SystemClock.elapsedRealtime()
                if (ticket != sampleGeneration || previous !== reference || !live() || now - requested > 300L)
                    return@execute
                history.update(change, now)
                evidence = history.snapshot(now)
                previous = sample.pixels
                resumeTracking()
                photoMotion?.followMotion(previewPlan[Skill.MOTION])
            }
        }
    }

    fun analyse() {
        // The video renderer samples its own ungraded frames directly on the GPU.
        if (mode == Mode.VIDEO || camera == null || busy || analysisPaused) return
        val now = SystemClock.elapsedRealtime()
        if (!live() || view.width == 0 || view.height == 0) {
            if (scene != null) stopAnalysis()
            return
        }
        if (scene != null && !history.snapshot(now).fresh) stopAnalysis()
        tapPriority = now < manualUntil
        val ticket = sampleGeneration
        val faces = focusLock == null && (mode == Mode.AUTO || mode == Mode.PORTRAIT) &&
            !detecting && now >= max(manualUntil, nextFace)
        val stream = sampler
        if (stream != null) {
            stream.request(view, faces) { result ->
                main.execute { acceptSample(ticket, now, result) }
            }
        } else {
            runCatching { fallbackThumbnail(view, faces) }.getOrNull()?.let { acceptSample(ticket, now, it) }
        }
    }

    private fun acceptSample(ticket: Int, requested: Long, sample: PreviewSample) {
        val cam = camera
        if (cam == null || ticket != sampleGeneration || !live() || SystemClock.elapsedRealtime() - requested > 1000L) {
            sample.bitmap?.recycle()
            return
        }
        val pixels = sample.pixels
        val now = SystemClock.elapsedRealtime()
        val current = Scene(pixels, previous.takeIf { history.snapshot(now).fresh })
        val eligible = mode == Mode.AUTO && !deviceProcessing && !flash && !current.moving && !shaking
        val direction = if (eligible && coaching && ev == 0 && !tapPriority && focusLock == null)
            meterModel?.predict(pixels) ?: 0 else 0
        val spacing = if (eligible && enhance && current.contrast && softwareHdr == HdrMode.AUTO)
            bracketModel?.predict(pixels) else null
        history.update(current, now, direction, spacing, shaking = shaking)
        evidence = history.snapshot(now)
        scene = current
        val decision = previewPlan
        if (decision.input.scene.motion) resumeTracking()
        else if (decision[Skill.COACH]) coach.update(pixels, current, face)
        previous = pixels
        photoMotion?.followMotion(decision[Skill.MOTION])
        if (focusLock != null || detecting || now < max(manualUntil, nextFace)) {
            sample.bitmap?.recycle()
            return
        }
        if (sample.nv21 == null && sample.bitmap == null) return
        detecting = true
        nextFace = now + 1600
        try {
            val frame = when {
                sample.nv21 != null -> InputImage.fromByteArray(sample.nv21, sample.faceWidth, sample.faceHeight,
                    0, InputImage.IMAGE_FORMAT_NV21)
                sample.bitmap != null -> InputImage.fromBitmap(sample.bitmap, 0)
                else -> return
            }
            detector.value.process(frame).addOnCompleteListener(main) { task ->
                detecting = false
                sample.bitmap?.recycle()
                val delivered = SystemClock.elapsedRealtime()
                if (ticket != sampleGeneration || !live() || focusLock != null || now < manualUntil ||
                    delivered - now > 1000L) return@addOnCompleteListener
                val box = if (task.isSuccessful) task.result.maxByOrNull { it.boundingBox.width() }?.boundingBox else null
                face = box?.let {
                    RectF(it.left.toFloat()/sample.faceWidth, it.top.toFloat()/sample.faceHeight,
                        it.right.toFloat()/sample.faceWidth, it.bottom.toFloat()/sample.faceHeight)
                        .takeIf { r -> r.intersect(0f,0f,1f,1f) }
                }
                val currentFace = face
                if (task.isSuccessful) history.observeFace(currentFace != null, delivered)
                evidence = history.snapshot(delivered)
                if (currentFace == null) previousFocus = null
                else if (previewPlan[Skill.METER] && now >= focusAfter && needsFaceFocus(previousFocus, currentFace)) {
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
        if (busy || analysisPaused || !canCapture()) return
        if (mode == Mode.VIDEO) {
            if (camera != null) video.toggle(rotation)
            return
        }
        val image = capture ?: return
        if (zoomPending) {
            view.removeCallbacks(applyZoom)
            applyZoom.run()
        }
        val now = SystemClock.elapsedRealtime()
        val motion = photoMotion
        val shakeNow = shake.isMoving()
        val scene = if (live()) history.snapshot(now).withShake(shakeNow) else SceneEvidence()
        val initial = plan(scene, now < manualUntil)
        var decision = initial
        if (scene.motion) autofocus.resumeTracking()
        motion?.followMotion(initial[Skill.MOTION])
        val shorter = if (initial[Skill.MOTION] && initial.frames == 1 && ev == 0 &&
            now - zoomChangedAt > 350L && focusLock?.locked != false)
            shorterExposure(motion?.meter?.reading, now, speedRange, isoRange, zoom, shakeNow) else null
        sampleGeneration++
        busy = true
        image.targetRotation = rotation
        val flashMode = if (decision[Skill.FLASH]) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        if (image.flashMode != flashMode) image.flashMode = flashMode

        fun finish(result: Result<Shot>, failure: String) {
            captureStatus = ""
            busy = false
            if (closed) return
            syncControls()
            stopAnalysis()
            result.onSuccess {
                shot = if (it.decisions.isEmpty()) it.copy(decisions = decision.notes(it.message)) else it
                message(it.message)
            }
                .onFailure {
                    android.util.Log.w("Luma",failure,it)
                    message(failure)
                }
        }

        if (decision[Skill.RAW]) {
            captureStatus = "Saving RAW + JPEG"
            takeRawPair(image, activity, worker, decision[Skill.DEVELOP]) { result ->
                finish(result, "RAW capture failed. Try again in JPEG.")
                if (result.isFailure && !closed) {
                    rawEnabled = false
                    persistCameraSettings()
                    bind()
                }
            }
            return
        }

        val bracket = decision.bracket
        val baseEv = decision.input.baseEv
        val control = camera?.cameraControl
        val count = decision.frames
        val frames = mutableListOf<File>()
        val context = activity.applicationContext
        fun saveFrames() {
            motion?.restore()
            if (bracket.isNotEmpty()) runCatching { control?.setExposureCompensationIndex(baseEv) }
            captureStatus = if (decision.makeCopy) "Processing" else "Saving"
            worker.execute {
                val result = runCatching {
                    savePhoto(context, frames.first(), frames.drop(1), decision)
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
                motion?.restore()
                if (decision.input.motionShutter != null && canCapture() && !analysisPaused &&
                    (error !is ImageCaptureException || error.imageCaptureError == ImageCapture.ERROR_CAPTURE_FAILED)) {
                    // Some devices advertise manual capture but reject this stream combination.
                    decision = initial
                    captureFrame()
                    return
                }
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
        if (shorter == null || motion == null) captureFrame()
        else motion.prepare(shorter) { applied ->
            if (!canCapture() || analysisPaused || photoMotion !== motion) {
                motion.restore()
                busy = false
                syncControls()
                return@prepare
            }
            if (applied) decision = CapturePlan.evaluate(initial.input.copy(motionShutter = shorter))
            captureFrame()
        }
    }
    fun close() {
        if (closed) return
        closed = true
        video.stop()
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
