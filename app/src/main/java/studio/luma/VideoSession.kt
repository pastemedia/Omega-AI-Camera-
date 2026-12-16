package studio.luma

import android.Manifest
import android.content.ContentResolver
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore.Video.Media
import android.util.Log
import android.util.Range
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraInfo
import androidx.camera.core.DynamicRange
import androidx.camera.core.Preview
import androidx.camera.video.AudioStats
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent.Finalize
import androidx.camera.video.VideoRecordEvent.Start
import androidx.compose.runtime.*

/** A range like 15–30 permits slow exposures. Only request an advertised fixed cadence. */
internal fun videoRate(ranges: Set<Range<Int>>, cinematic: Boolean): Range<Int>? {
    val fps = if (cinematic) 24 else 30
    return ranges.firstOrNull { it.lower == fps && it.upper == fps }
}

// A vendor may fail one capability query while reporting the others correctly.
private inline fun <T> capability(read: () -> T): T? = try {
    read()
} catch (failure: RuntimeException) {
    Log.w("Luma", "Optional video capability unavailable", failure)
    null
}

internal fun movieOutput(resolver: ContentResolver): MediaStoreOutputOptions {
    val values = ContentValues().apply {
        put(Media.DISPLAY_NAME, "Luma_${System.currentTimeMillis()}.mp4")
        put(Media.MIME_TYPE, "video/mp4")
        put(Media.RELATIVE_PATH, "Movies/Luma")
    }
    // CameraX handles insertion, pending status and final publication.
    return MediaStoreOutputOptions.Builder(resolver, Media.EXTERNAL_CONTENT_URI)
        .setContentValues(values).build()
}

/** CameraX may finalize a playable prefix after an interruption. Never delete that file. */
internal fun reviewableMovie(error: Int, uri: Uri, bytes: Long): Boolean =
    uri != Uri.EMPTY && bytes > 0 && when (error) {
        Finalize.ERROR_NONE, Finalize.ERROR_FILE_SIZE_LIMIT_REACHED, Finalize.ERROR_DURATION_LIMIT_REACHED,
        Finalize.ERROR_SOURCE_INACTIVE, Finalize.ERROR_INSUFFICIENT_STORAGE -> true
        else -> false
    }

/** All state changes and callbacks run on the main thread. CameraX owns encoding and disk I/O. */
internal class VideoSession(private val activity: MainActivity, private val message: (String) -> Unit) {
    private var capture: VideoCapture<Recorder>? = null
    private var recording by mutableStateOf<Recording?>(null)
    private var afterStop: (() -> Unit)? = null
    val active get() = recording != null
    private var started by mutableStateOf(false)
    val starting get() = active && !started && !stopping
    var stopping by mutableStateOf(false)
        private set
    var elapsedMs by mutableLongStateOf(0)
        private set
    var graded by mutableStateOf(false)
    var label by mutableStateOf("")
        private set
    var latest by mutableStateOf<Uri?>(null)
        private set
    var audio by mutableStateOf(false)
    var stabilized by mutableStateOf(false)
        private set

    @Suppress("DEPRECATION")
    fun buildPreview(info: CameraInfo, steady: Boolean): Preview {
        check(!active)
        val builder = Preview.Builder().setTargetAspectRatio(AspectRatio.RATIO_16_9)
            .setDynamicRange(DynamicRange.SDR)
        // On supported lenses CameraX applies preview stabilization to both outputs.
        // Leave unsupported options unset. Explicit OFF would veto the other use case.
        if (steady && capability { Preview.getPreviewCapabilities(info).isStabilizationSupported } == true)
            builder.setPreviewStabilizationEnabled(true)
        return builder.build()
    }

    fun build(info: CameraInfo, cinematic: Boolean, steady: Boolean = cinematic): VideoCapture<Recorder> {
        check(!active)
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)))
            .apply { if (cinematic) setAspectRatio(AspectRatio.RATIO_16_9) }
            .build()
        val builder = VideoCapture.Builder(recorder).setDynamicRange(DynamicRange.SDR)
        if (steady) {
            capability { videoRate(info.supportedFrameRateRanges, cinematic) }?.let { builder.setTargetFrameRate(it) }
            if (capability { Recorder.getVideoCapabilities(info).isStabilizationSupported } == true)
                builder.setVideoStabilizationEnabled(true)
        }
        return builder.build().also { capture = it }
    }

    fun bound(preview: Preview) {
        val video = capture ?: return
        val lines = video.resolutionInfo?.cropRect?.let { minOf(it.width(), it.height()) }
        val size = if (lines != null && lines > 0) "${lines}p" else "SDR"
        val rate = video.targetFrameRate
        val cadence = if (rate.lower == rate.upper && rate.lower > 0) "${rate.lower} fps" else "Auto"
        label = "$size · $cadence"
        stabilized = preview.isPreviewStabilizationEnabled || video.isVideoStabilizationEnabled
    }

    fun reset() {
        afterStop = null
        stop()
        capture = null
        graded = false
        stabilized = false
        label = ""
    }

    fun toggle(rotation: Int) {
        if (active) return stop()
        val video = capture ?: return
        try {
            video.targetRotation = rotation
            val pending = video.output.prepareRecording(activity, movieOutput(activity.contentResolver))
            val withAudio = audio
            if (withAudio) {
                if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    audio = false
                    message("Microphone permission lost. Tap record for silent video.")
                    return
                }
                pending.withAudioEnabled()
            }
            var audioInterrupted = false
            recording = pending.start(activity.mainExecutor) { event ->
                if (event is Start) started = true
                val stats = event.recordingStats
                elapsedMs = stats.recordedDurationNanos / 1_000_000L
                if (withAudio && (stats.audioStats.hasError() ||
                        stats.audioStats.audioState == AudioStats.AUDIO_STATE_SOURCE_SILENCED))
                    audioInterrupted = true
                if (event is Finalize) finish(event, audioInterrupted)
            }
        } catch (e: RuntimeException) {
            Log.w("Luma", "Could not start video", e)
            if (audio) {
                audio = false
                message("Could not start with audio. Try silent video.")
            } else message("Could not start video. Check storage or switch lenses.")
        }
    }

    fun stop() {
        val current = recording ?: return
        if (stopping) return
        // Keep a strong reference until Finalize, including if the Activity pauses.
        stopping = true
        current.stop()
    }

    /** On renderer failure, finish the existing MP4 before rebinding to the plain camera. */
    fun stopThen(action: () -> Unit) {
        graded = false
        if (!active) return action()
        afterStop = action
        stop()
    }

    private fun finish(event: Finalize, audioInterrupted: Boolean) {
        // Storage exhaustion and source interruptions can finalize without a user stop.
        // Closing the handle is idempotent if stop() already closed it.
        recording?.close()
        recording = null
        started = false
        stopping = false
        elapsedMs = 0L
        val uri = event.outputResults.outputUri
        val reviewable = reviewableMovie(event.error, uri, event.recordingStats.numBytesRecorded)
        if (reviewable) latest = uri
        if (event.hasError()) Log.w("Luma", "Video ended with error ${event.error}", event.cause)
        val fallback = afterStop
        afterStop = null
        if (activity.isDestroyed) return
        message(when {
            event.error == Finalize.ERROR_INSUFFICIENT_STORAGE ->
                if (reviewable) "Storage full. Check the partial clip." else "Not enough storage for video"
            event.error == Finalize.ERROR_NO_VALID_DATA -> "Recording too short to save"
            !reviewable -> "Could not save video"
            event.hasError() -> "Recording interrupted. Check the clip."
            audioInterrupted -> "Video saved · Audio interrupted"
            else -> "Video saved to Movies/Luma"
        })
        fallback?.invoke()
    }
}
