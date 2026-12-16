package studio.luma

import android.content.Context
import android.graphics.Bitmap
import studio.luma.Skill.*
import kotlin.math.roundToInt

internal fun sampleColours(source: Bitmap): IntArray {
    val small = Bitmap.createScaledBitmap(source, 100, 100, true)
    return try {
        IntArray(10_000).also { small.getPixels(it, 0, 100, 0, 0, 100, 100) }
    } finally {
        if (small !== source) small.recycle()
    }
}

internal class ColourPass(private val style: StyleRenderer?, private val filter: FilterRenderer?) {
    fun render(pixel: Int, x: Int, y: Int): Int {
        val graded = style?.render(pixel, x, y) ?: pixel
        return filter?.render(graded) ?: graded
    }
}

internal class EditTrace {
    var face: CaptureNote? = null
    var style: CaptureNote? = null
    var filter: CaptureNote? = null
    var retouched = false
    var appliedFilter: PhotoFilter? = null
    val changed get() = retouched || style != null || appliedFilter != null
    val notes get() = listOfNotNull(face, style, filter)
}

/**
 * Scoped to one decoded image or one frozen preview. Detection and neural
 * recipes are lazy, so sliding a control never runs the same inference twice.
 * For a full photo the target is the source itself. Resolve inputs before
 * writing pixels, and combine pointwise transforms with the existing row pass.
 */
internal class PhotoEdits(
    private val context: Context,
    private val source: Bitmap,
    private val samples: IntArray = sampleColours(source),
    detect: (Bitmap) -> List<FaceRegion>? = FaceRetouch::detect,
    private val predict: (Context, Bitmap, PhotoStyle) -> FloatArray? = Retouch::predict
) {
    private val faces by lazy { detect(source) }
    private val recipes = mutableMapOf<PhotoStyle, FloatArray?>()

    fun prepare(target: Bitmap, initial: CapturePlan, trace: EditTrace): ColourPass? {
        if (!initial[EDITS]) return null
        require(target.width == source.width && target.height == source.height)
        val look = checkNotNull(initial.input.look)
        val regions = if (initial[CHECK_FACES]) faces else null
        val plan = initial.afterPhoto(samples, regions?.size)
        val renderer = plan.style?.let {
            if (it.style !in recipes) recipes[it.style] = predict(context, source, it.style)
            val recipe = recipes[it.style]
            val method = if (recipe != null) "the on-device model" else "local image statistics"
            trace.style = CaptureNote("Photo style", "${it.style.title} at ${it.strength.percent()} using $method.")
            StyleRenderer(it.style, samples, it.strength, recipe, target.width, target.height)
        }
        if (look.hasRetouch) {
            trace.retouched = plan[RETOUCH] && FaceRetouch.apply(target, regions.orEmpty(), look.retouch)
            val detail = when {
                !plan[RETOUCH] -> "${plan.reason(RETOUCH)} Retouch skipped."
                !trace.retouched -> "No suitable skin detail to soften. Retouch skipped."
                else -> "Gently softened skin at ${look.retouch.percent()} while protecting facial features."
            }
            trace.face = CaptureNote("Face retouch", detail)
        }
        val chosen = plan.filter
        if (look.hasFilter) {
            trace.appliedFilter = chosen
            val detail = when {
                chosen == null -> "No filter applied. ${plan.reason(FILTER)}"
                plan[AUTO_FILTER] -> "${chosen.title} at ${look.filterStrength.percent()}. " +
                    filterRationale(chosen, plan[PHOTO_FACE])
                else -> "${chosen.title} at ${look.filterStrength.percent()}."
            }
            trace.filter = CaptureNote(if (plan[AUTO_FILTER]) "Auto filter" else "Filter", detail)
        }
        if (renderer == null && chosen == null) return null
        return ColourPass(renderer, chosen?.let { FilterRenderer(it, look.filterStrength) })
    }

    fun apply(target: Bitmap, plan: CapturePlan, trace: EditTrace = EditTrace()): EditTrace {
        val pass = prepare(target, plan, trace)
        if (pass != null) target.transformBands { pixel, x, y -> pass.render(pixel, x, y) }
        return trace
    }
}

private fun Float.percent() = "${(coerceIn(0f, 1f) * 100).roundToInt()}%"

/** Used off the UI thread. Every edit starts from the untouched preview. */
internal class EditPreview(context: Context, private val source: Bitmap) {
    private val edits = PhotoEdits(context, source)
    private var trace = EditTrace()

    @Synchronized
    fun render(look: Look): Bitmap {
        val output = checkNotNull(source.copy(Bitmap.Config.ARGB_8888, true))
        trace = edits.apply(output, CapturePlan.forEdit(look))
        return output
    }

    fun faceStatus() = trace.face?.detail.orEmpty()
    fun filterStatus() = trace.filter?.detail.orEmpty()
}
