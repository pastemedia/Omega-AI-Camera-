package studio.luma

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore.Images.Media
import android.util.Log
import androidx.camera.core.CameraInfo
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import java.util.concurrent.Executor
import kotlin.math.sqrt

internal fun supportsRaw(info: CameraInfo): Boolean = runCatching {
    ImageCapture.OUTPUT_FORMAT_RAW_JPEG in
        ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
}.getOrDefault(false)

/**
 * The sensor file and its camera JPEG are separate CameraX results in either order.
 * Save both directly to MediaStore, so a development failure cannot lose either.
 */
internal fun takeRawPair(
    camera: ImageCapture,
    context: Context,
    worker: Executor,
    develop: Boolean = false,
    onDone: (Result<Shot>) -> Unit
) {
    val resolver = context.applicationContext.contentResolver
    val name = "Luma_${System.currentTimeMillis()}"
    fun target(extension: String, mime: String): ImageCapture.OutputFileOptions {
        val values = ContentValues().apply {
            put(Media.DISPLAY_NAME, "$name.$extension")
            put(Media.MIME_TYPE, mime)
            put(Media.RELATIVE_PATH, "DCIM/Luma")
        }
        return ImageCapture.OutputFileOptions.Builder(resolver, Media.EXTERNAL_CONTENT_URI, values).build()
    }

    // Serialize callbacks on the main thread. Disk output itself runs on CameraX's IO executor.
    val main = Handler(Looper.getMainLooper())
    val pair = RawPair<Uri>()
    var error: Throwable? = null
    var finished = false
    val finish = Runnable {
        if (finished) return@Runnable
        finished = true
        val jpeg = pair.jpeg
        val dng = pair.raw
        when {
            jpeg == null && dng == null -> onDone(Result.failure(error ?: IllegalStateException("Missing RAW capture")))
            jpeg == null -> {
                val only = checkNotNull(dng)
                onDone(Result.success(Shot(only, only, "DNG saved · JPEG unavailable", raw = only)))
            }
            dng == null -> onDone(Result.success(Shot(jpeg, jpeg, "JPEG saved · RAW unavailable")))
            !develop -> onDone(Result.success(Shot(jpeg, jpeg, "JPEG and DNG saved", raw = dng)))
            else -> worker.execute {
                val copy = runCatching { developRaw(resolver, dng, name) }
                    .onFailure { Log.w("Luma", "Could not develop DNG", it) }.getOrNull()
                val status = if (copy != null) "JPEG, DNG and developed copy saved"
                    else "JPEG and DNG saved · Development unavailable"
                main.post { onDone(Result.success(Shot(jpeg, copy ?: jpeg, status, raw = dng))) }
            }
        }
    }
    val callback = object : ImageCapture.OnImageSavedCallback {
        override fun onImageSaved(output: ImageCapture.OutputFileResults) {
            if (finished) return
            output.savedUri?.let { uri ->
                when (output.imageFormat) {
                    ImageFormat.RAW_SENSOR -> pair.raw = uri
                    ImageFormat.JPEG -> pair.jpeg = uri
                }
            }
            main.removeCallbacks(finish)
            if (pair.complete) finish.run()
            else main.postDelayed(finish, if (error == null) 30000L else 1000L)
        }

        override fun onError(exception: ImageCaptureException) {
            if (finished) return
            error = exception
            // Allow an already-running companion write to report a partial success.
            main.removeCallbacks(finish)
            main.postDelayed(finish, if (pair.empty) 3000L else 1000L)
        }
    }
    try {
        // A stalled vendor capture must not leave the shutter disabled indefinitely.
        // Allow for long manual exposures before the first file is delivered.
        main.postDelayed(finish, 180_000L)
        camera.takePicture(
            target("dng", "image/x-adobe-dng"), target("jpg", "image/jpeg"),
            context.mainExecutor, callback
        )
    } catch (e: RuntimeException) {
        main.removeCallbacks(finish)
        error = e
        finish.run()
    }
}

/** Develop a separate, display-ready sRGB JPEG from the DNG on devices with a RAW decoder. */
private fun developRaw(resolver: ContentResolver, raw: Uri, name: String): Uri {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, raw)) { decoder, info, _ ->
        val size = info.size
        val pixels = size.width.toLong() * size.height
        // Don't label a tiny embedded thumbnail as a developed photo. Leave headroom for
        // the platform decoder, which may need full sensor buffers before scaling.
        require(pixels >= 1_000_000L && pixels <= Runtime.getRuntime().maxMemory() / 10)
        val scale = sqrt(8_000_000.0 / pixels)
        if (scale < 1) decoder.setTargetSize((size.width * scale).toInt(), (size.height * scale).toInt())
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.isMutableRequired = true
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }
    try {
        val sample = Bitmap.createScaledBitmap(bitmap, 120, 120, true)
        val values = IntArray(120 * 120)
        sample.getPixels(values, 0, 120, 0, 0, 120, 120)
        sample.recycle()
        val tone = RawTone(values)
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            for (i in row.indices) row[i] = tone.render(row[i])
            bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1)
        }
        return resolver.publish("${name}_developed") {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it))
        }
    } finally {
        bitmap.recycle()
    }
}
