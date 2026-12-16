package studio.luma

import android.content.*
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.provider.MediaStore.Images.Media
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.io.*
import java.util.concurrent.TimeUnit
import kotlin.math.*

data class Shot(val original: Uri, val result: Uri, val message: String, val raw: Uri? = null, val label: String = "Enhanced",
    val decisions: List<CaptureNote> = emptyList())

internal fun ContentResolver.publish(name: String, write: (OutputStream) -> Unit): Uri {
    val values = ContentValues().apply {
        put(Media.DISPLAY_NAME, "$name.jpg")
        put(Media.MIME_TYPE, "image/jpeg")
        put(Media.RELATIVE_PATH, "DCIM/Luma")
        put(Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(insert(Media.EXTERNAL_CONTENT_URI, values))
    try {
        checkNotNull(openOutputStream(uri)).use(write)
        values.clear()
        values.put(Media.IS_PENDING, 0)
        check(update(uri, values, null, null) == 1)
        return uri
    } catch (e: Throwable) {
        delete(uri, null, null)
        throw e
    }
}

internal fun savePhoto(context: Context, file: File, extras: List<File>, plan: CapturePlan): Shot {
    val bracketed = plan[Skill.HDR]
    val night = plan[Skill.NIGHT]
    val resolver = context.contentResolver
    val name = "Luma_${System.currentTimeMillis()}"
    val original = resolver.publish(name + "_original") { out -> file.inputStream().use { it.copyTo(out) } }
    if (!plan.makeCopy) return Shot(original, original, "Saved", decisions = plan.notes("Camera JPEG saved."))
    return runCatching {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val size = info.size
            val heap = Runtime.getRuntime().maxMemory()
            val limit = if (extras.isEmpty()) min(16_000_000L, heap/16) else min(12_000_000L, heap/24)
            val scale = sqrt(limit.toDouble() / (size.width.toLong()*size.height))
            if (scale < 1) decoder.setTargetSize((size.width*scale).toInt(), (size.height*scale).toInt())
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
        try {
            // Processing changes the SDR pixels. Reusing their old Ultra HDR
            // gain map would corrupt highlights on HDR displays. The published
            // camera original keeps the complete file and metadata.
            if (Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap()) bitmap.setGainmap(null)
            val merged = when {
                bracketed -> fuseHdr(bitmap, extras)
                night -> stackNight(bitmap, extras)
                else -> 0
            }
            val resolved = plan.afterFusion(merged)
            val trace = ProcessingTrace()
            if (!processPhoto(context, bitmap, resolved, trace))
                return Shot(original, original, "No person detected · Original saved",
                    decisions = resolved.notes("No person was detected. Only the original JPEG was saved."))
            val result = resolver.publish(name) { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
            val status = when {
                bracketed && merged > 0 -> "HDR · ${merged+1} frames combined"
                bracketed -> "HDR unavailable · Single frame saved"
                merged > 0 -> "Night · ${merged+1} frames combined"
                night -> "Night · Single frame saved"
                else -> "Saved with original"
            }
            Shot(original, result, status, label = resolved.style?.style?.title ?: "Enhanced",
                decisions = resolved.notes("Original and processed JPEGs saved.", trace))
        } finally { bitmap.recycle() }
    }.getOrElse {
        android.util.Log.w("Luma", "Processing failed", it)
        Shot(original, original, "Processing unavailable · Original saved",
            decisions = plan.notes("Processing failed. Only the original JPEG was saved."))
    }
}

private fun subject(photo: Bitmap): Bitmap? {
    val scale = min(1f, 640f/max(photo.width, photo.height))
    val small = Bitmap.createScaledBitmap(photo, (photo.width*scale).roundToInt(), (photo.height*scale).roundToInt(), true)
    val client = Segmentation.getClient(SelfieSegmenterOptions.Builder()
        .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build())
    try {
        val mask = Tasks.await(client.process(InputImage.fromBitmap(small,0)), 15, TimeUnit.SECONDS)
        val data = mask.buffer
        val pixels = IntArray(mask.width*mask.height) {
            val x = ((data.float - .16f)/.68f).coerceIn(0f,1f)
            Color.rgb(0,0,(255*x*x*(3-2*x)).toInt())
        }
        if (pixels.count { (it and 255) > 180 } < pixels.size/100) return null
        return Bitmap.createBitmap(pixels, mask.width, mask.height, Bitmap.Config.ARGB_8888)
    } finally {
        client.close()
        if (small !== photo) small.recycle()
    }
}

// Work one row at a time so full camera frames do not require several full-size copies.
internal fun processPhoto(
    context: Context, photo: Bitmap, plan: CapturePlan, trace: ProcessingTrace = ProcessingTrace()
): Boolean {
    require(plan.merged != null)
    val mode = plan.processingMode
    val blur = plan.input.blur
    val look = plan.style
    if (!plan[Skill.TONE] && look == null) return true
    val w = photo.width
    val h = photo.height
    val mask = if (plan[Skill.MASK]) {
        val person = subject(photo) ?: return false
        trace.maskUsed = true
        if (plan[Skill.DEPTH]) refinePortraitDepth(context, photo, person).also {
            trace.depthUsed = it !== person
        } else person
    } else null
    val sample = Bitmap.createScaledBitmap(photo, 100, 100, true)
    val pixels = IntArray(10000)
    sample.getPixels(pixels,0,100,0,0,100,100)
    if (sample !== photo) sample.recycle()
    val renderer = look?.let {
        StyleRenderer(it.style, pixels, it.strength, Retouch.predict(context, photo, it.style), w, h)
    }
    // A phone-processed JPEG or a fused bracket already has its own tone mapping.
    trace.styleUsed = renderer != null
    val tone = if (plan[Skill.TONE]) Tone(Scene(pixels).average, mode == Mode.NIGHT) else null
    if (tone == null) {
        if (renderer != null) photo.transformBands { pixel, x, y -> renderer.render(pixel, x, y) }
        return true
    }
    // Measure the remaining noise after Night stacking. Vendor images and
    // successfully fused HDR brackets returned above have their own processing.
    trace.noiseChecked = plan[Skill.DENOISE]
    val filter = if (trace.noiseChecked) NoiseReduction.prepare(context, photo) {
        trace.noiseUnavailable = true
    } else null
    trace.filtered = filter != null
    val bg = mask?.let {
        val ratio = (max(w,h) / (480f - 404f*blur)).coerceAtLeast(2f)
        // Prefilter in stages to avoid aliasing fine detail.
        var current = photo
        var divisor = 2f
        while (true) {
            val factor = min(divisor,ratio)
            val next = Bitmap.createScaledBitmap(current, max(1,(w/factor).toInt()), max(1,(h/factor).toInt()),true)
            if (current !== photo && current !== next) current.recycle()
            current = next
            if (factor == ratio) break
            divisor *= 2
        }
        current
    }
    val strip = Bitmap.createBitmap(w,1,Bitmap.Config.ARGB_8888)
    val canvas = Canvas(strip)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val rect = Rect()
    fun row(image: Bitmap, y: Int, row: IntArray) {
        rect.set(0,-y,w,h-y)
        canvas.drawBitmap(image,null,rect,paint)
        strip.getPixels(row,0,w,0,0,w,1)
    }
    val alpha = IntArray(w) { 255 }
    val background = IntArray(w)
    var prev = IntArray(w)
    var line = IntArray(w)
    var next = IntArray(w)
    val output = IntArray(w)
    photo.getPixels(line,0,w,0,0,w,1)
    line.copyInto(prev)
    for (y in 0 until h) {
        photo.getPixels(next,0,w,0,min(h-1,y+1),w,1)
        if (mask != null && bg != null) {
            row(mask,y,alpha)
            row(bg,y,background)
        }
        for (x in 0 until w) {
            val rgb = filter?.restore(line[x], prev[x], next[x], line[max(0,x-1)], line[min(w-1,x+1)])
                ?: line[x]
            val processed = tone.render(rgb, background[x], (alpha[x] and 255)/255f)
            output[x] = renderer?.render(processed,x,y) ?: processed
        }
        photo.setPixels(output,0,w,0,y,w,1)
        val old = prev
        prev = line
        line = next
        next = old
    }
    mask?.recycle()
    bg?.recycle()
    strip.recycle()
    return true
}
