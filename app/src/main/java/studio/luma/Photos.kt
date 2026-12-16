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

internal fun ContentResolver.publish(name: String, raw: Boolean = false, write: (OutputStream) -> Unit): Uri {
    val values = ContentValues().apply {
        put(Media.DISPLAY_NAME, if (raw) "$name.dng" else "$name.jpg")
        put(Media.MIME_TYPE, if (raw) "image/x-adobe-dng" else "image/jpeg")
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
        // Preserve the write failure even if the media provider becomes unavailable.
        try {
            delete(uri, null, null)
        } catch (cleanup: RuntimeException) {
            e.addSuppressed(cleanup)
        }
        throw e
    }
}

/** CameraX delivers a complete file. Do not publish an empty or truncated read. */
internal fun ContentResolver.publishCameraFile(name: String, file: File, raw: Boolean = false): Uri {
    val expected = file.length()
    if (expected <= 0) throw IOException("Camera output is missing or empty")
    return publish(name, raw) { out ->
        val copied = file.inputStream().use { it.copyTo(out, 64 * 1024) }
        if (copied != expected) throw IOException("Camera output changed while saving")
    }
}

/** Decode the underlying file with orientation applied. Never write the camera original. */
private fun workingBitmap(source: ImageDecoder.Source, burst: Boolean = false): Bitmap {
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val size = info.size
        val heap = Runtime.getRuntime().maxMemory()
        val limit = if (burst) min(12_000_000L, heap/24) else min(16_000_000L, heap/16)
        val scale = sqrt(limit.toDouble() / (size.width.toLong()*size.height))
        if (scale < 1) decoder.setTargetSize(max(1, (size.width*scale).toInt()), max(1, (size.height*scale).toInt()))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.isMutableRequired = true
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }
    // A gain map belongs to the original SDR image and cannot be reused on edited pixels.
    if (Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap()) bitmap.setGainmap(null)
    return bitmap
}

/** Review is a separate user action, including when the source was a Pro JPEG. */
internal fun saveEditedCopy(context: Context, shot: Shot, source: Uri, look: Look): Shot {
    require(source != shot.raw && (source == shot.original || source == shot.result))
    val plan = CapturePlan.forEdit(look)
    if (!plan[Skill.EDITS]) return shot.copy(message = "No edits selected")
    val resolver = context.contentResolver
    val bitmap = workingBitmap(ImageDecoder.createSource(resolver, source))
    try {
        val edits = PhotoEdits(context, bitmap).apply(bitmap, plan)
        if (!edits.changed) return shot.copy(message = edits.notes.firstOrNull()?.detail ?: "No changes applied")
        val uri = resolver.publish("Luma_${System.currentTimeMillis()}_edit") {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it))
        }
        val base = if (source == shot.original) "the original JPEG" else "the displayed copy"
        val notes = shot.decisions.takeWhile { it.title != "Review edit" } +
            CaptureNote("Review edit", "The latest edit started from $base. Previous files are unchanged.") +
            edits.notes + CaptureNote("Edited result", "Saved a separate JPEG in DCIM/Luma.")
        return shot.copy(result = uri, label = "Edited", message = "Edited copy saved", decisions = notes)
    } finally {
        bitmap.recycle()
    }
}

internal fun savePhoto(
    context: Context, file: File, extras: List<File>, plan: CapturePlan,
    imageSource: (File) -> ImageDecoder.Source = ImageDecoder::createSource
): Shot {
    val bracketed = plan[Skill.HDR]
    val night = plan[Skill.NIGHT]
    val resolver = context.contentResolver
    val name = "Luma_${System.currentTimeMillis()}"
    val original = resolver.publishCameraFile(name + "_original", file)
    if (!plan.makeCopy) return Shot(original, original, "Saved", decisions = plan.notes("Camera JPEG saved."))
    return runCatching {
        val bitmap = workingBitmap(imageSource(file), extras.isNotEmpty())
        try {
            val merged = when {
                bracketed -> fuseHdr(bitmap, extras)
                night -> stackNight(bitmap, extras)
                else -> 0
            }
            val resolved = plan.afterFusion(merged)
            val trace = ProcessingTrace()
            if (!processPhoto(context, bitmap, resolved, trace))
                return Shot(original, original, "Blur unavailable · Original saved",
                    decisions = resolved.notes("Only the original JPEG was saved.", trace))
            if (!resolved[Skill.SOFTWARE] && trace.softLight == null && !trace.edits.changed)
                return Shot(original, original, "Original saved · No edits applied",
                    decisions = resolved.notes("Only the camera JPEG was needed.", trace))
            val result = resolver.publish(name) { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
            val status = when {
                bracketed && merged > 0 -> "HDR · ${merged+1} frames combined"
                bracketed -> "HDR unavailable · Single frame saved"
                merged > 0 -> "Night · ${merged+1} frames combined"
                night -> "Night · Single frame saved"
                trace.blurSkipped -> "Edits saved without background blur"
                else -> "Saved with original"
            }
            Shot(original, result, status, label = trace.edits.appliedFilter?.title
                ?: resolved.style?.style?.title ?: if (trace.edits.retouched) "Retouched" else "Enhanced",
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
    context: Context, photo: Bitmap, plan: CapturePlan, trace: ProcessingTrace = ProcessingTrace(),
    softModel: (Context) -> SoftModel? = { SoftModel.load(it) },
    personMask: (Bitmap) -> Bitmap? = ::subject
): Boolean {
    require(plan.merged != null)
    val mode = plan.processingMode
    val blur = plan.input.blur
    val soft = if (plan[Skill.SOFT]) {
        // Estimate grain on the actual JPEG or merged frame, before edits.
        val prediction = softModel(context)?.predict(softPhotoSamples(photo))
        if (prediction == null) {
            // No pixels changed yet. Preserve the same burst and lens choices
            // and let the ordinary tone and noise rules handle this capture.
            val fallback = CapturePlan.evaluate(plan.input.copy(softLight = false)).afterFusion(plan.merged)
            return processPhoto(context, photo, fallback, trace, personMask = personMask)
        }
        val recipe = if (plan.input.denoise) prediction else prediction.copy(strength = 0f)
        trace.softLight = recipe
        SoftPhoto(recipe)
    } else null
    if (soft == null && !plan[Skill.TONE] && !plan[Skill.EDITS]) return true
    val w = photo.width
    val h = photo.height
    val mask = if (plan[Skill.MASK]) {
        val person = try {
            personMask(photo)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            android.util.Log.w("Luma", "Portrait mask unavailable", e)
            null
        } catch (_: LinkageError) {
            null
        }
        if (person == null) {
            trace.blurSkipped = true
            // A failed person mask cannot veto Soft light or independent edits.
            if (soft == null) {
                if (!plan[Skill.EDITS]) return false
                return PhotoEdits(context, photo).apply(photo, plan, trace.edits).changed
            }
            null
        } else {
            trace.maskUsed = true
            if (plan[Skill.DEPTH]) refinePortraitDepth(context, photo, person).also {
                trace.depthUsed = it !== person
            } else person
        }
    } else null
    val pixels = if (plan[Skill.TONE] || plan[Skill.EDITS]) sampleColours(photo) else IntArray(0)
    val tone = if (plan[Skill.TONE]) Tone(Scene(pixels).average, mode == Mode.NIGHT) else null
    val renderer = if (plan[Skill.EDITS]) {
        // Account for the shadow lift that the full-resolution pass will apply.
        val gradedSample = when {
            soft != null -> IntArray(pixels.size) { soft.tone(pixels[it]) }
            tone != null && plan[Skill.BALANCE] -> IntArray(pixels.size) { tone.render(pixels[it], 0, 1f) }
            else -> pixels
        }
        PhotoEdits(context, photo, gradedSample).prepare(photo, plan, trace.edits)
    } else null
    if (tone == null && mask == null && soft?.smoothing != true) {
        if (soft != null || renderer != null) photo.transformBands { pixel, x, y ->
            val processed = soft?.tone(pixel) ?: pixel
            renderer?.render(processed, x, y) ?: processed
        }
        return true
    }
    // The legacy filter is mutually exclusive with Soft light's spatial pass.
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
            val processed = if (soft != null) {
                val rgb = soft.render(line[x], prev[x], next[x], line[max(0,x-1)], line[min(w-1,x+1)])
                soft.composite(rgb, background[x], alpha[x] and 255)
            } else {
                val rgb = filter?.restore(line[x], prev[x], next[x], line[max(0,x-1)], line[min(w-1,x+1)])
                    ?: line[x]
                checkNotNull(tone).render(rgb, background[x], (alpha[x] and 255)/255f)
            }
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
