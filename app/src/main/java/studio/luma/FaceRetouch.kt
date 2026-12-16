package studio.luma

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import java.util.concurrent.TimeUnit
import kotlin.math.*

// Coordinates belong to the decoded photograph. Keep no image, tracking ID,
// or reference to an ML Kit detection after the current shot.
internal data class FaceRegion(
    val bounds: RectF,
    val eyeA: PointF?, val eyeB: PointF?, val nose: PointF?,
    val mouthA: PointF?, val mouthB: PointF?
)

internal object FaceRetouch {
    /** Worker thread only. Empty means no detected face, null means detection failed. */
    fun detect(photo: Bitmap): List<FaceRegion>? = try {
        val scale = min(1f, 960f / max(photo.width, photo.height))
        val w = (photo.width * scale).roundToInt().coerceAtLeast(1)
        val h = (photo.height * scale).roundToInt().coerceAtLeast(1)
        val sx = photo.width.toFloat() / w
        val sy = photo.height.toFloat() / h
        // Own the small input even after a timeout so the caller can immediately
        // resume processing or recycle the full photograph.
        val preview = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(preview).drawBitmap(photo, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        val detector = FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setMinFaceSize(.08f).build())
        var pending: Task<*>? = null
        try {
            val task = detector.process(InputImage.fromBitmap(preview, 0))
            pending = task
            Tasks.await(task, 8, TimeUnit.SECONDS).map { face ->
                fun point(id: Int) = face.getLandmark(id)?.position?.let { PointF(it.x * sx, it.y * sy) }
                val b = face.boundingBox
                FaceRegion(RectF(b.left * sx, b.top * sy, b.right * sx, b.bottom * sy),
                    point(FaceLandmark.LEFT_EYE), point(FaceLandmark.RIGHT_EYE),
                    point(FaceLandmark.NOSE_BASE), point(FaceLandmark.MOUTH_LEFT), point(FaceLandmark.MOUTH_RIGHT))
            }
        } finally {
            fun release() { detector.close(); preview.recycle() }
            if (pending == null || pending.isComplete) release()
            else pending.addOnCompleteListener { release() }
        }
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    } catch (e: Exception) {
        Log.w("Luma", "Skipping face detection", e)
        null
    } catch (_: LinkageError) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    /** Gently even out luminance without changing face shape or skin colour. */
    fun apply(photo: Bitmap, faces: List<FaceRegion>, strength: Float, model: SkinModel? = null): Boolean {
        if (!strength.isFinite() || strength <= 0f || faces.isEmpty() || photo.isRecycled ||
            !photo.isMutable || photo.config != Bitmap.Config.ARGB_8888) return false
        var changed = false
        for (face in faces) {
            try {
                if (smooth(photo, face, min(strength, 1f), model)) changed = true
            } catch (_: OutOfMemoryError) {
                break
            } catch (failure: RuntimeException) {
                Log.w("Luma", "Skipping face retouch", failure)
                break
            }
        }
        return changed
    }

    private fun colorEdge(pixel: Int, rg: Int, bg: Int): Boolean {
        val green = pixel shr 8 and 255
        return abs((pixel shr 16 and 255) - green - rg) >= 32 || abs((pixel and 255) - green - bg) >= 32
    }

    private fun smooth(photo: Bitmap, face: FaceRegion, strength: Float, model: SkinModel?): Boolean {
        val a = face.eyeA ?: return false
        val b = face.eyeB ?: return false
        val nose = face.nose ?: return false
        val left = face.mouthA ?: return false
        val right = face.mouthB ?: return false
        val bounds = face.bounds
        if (!listOf(a,b,nose,left,right).all { bounds.contains(it.x, it.y) }) return false
        val ox = (a.x + b.x) / 2
        val oy = (a.y + b.y) / 2
        val dx = b.x - a.x
        val dy = b.y - a.y
        val length = hypot(dx, dy)
        if (length < 18 || length / bounds.width() !in .20f.. .64f) return false
        // Measure offsets in eye separations, with the second axis pointing
        // towards the mouth. The mask follows head roll in either direction.
        val sign = if ((nose.y - oy) * dx >= (nose.x - ox) * dy) 1f else -1f
        val ux = sign * dx / (length * length)
        val uy = sign * dy / (length * length)
        fun u(p: PointF) = (p.x - ox) * ux + (p.y - oy) * uy
        fun v(p: PointF) = (p.y - oy) * ux - (p.x - ox) * uy
        val noseX = u(nose)
        val noseY = v(nose)
        val lips = min(v(left), v(right))
        if (abs(noseX) > .48f || noseY !in .14f.. .85f || lips !in .54f..1.45f || lips < noseY) return false

        val start = max(0, bounds.left.toInt())
        val top = max(0, bounds.top.toInt())
        val w = min(photo.width, bounds.right.toInt()) - start
        val end = min(photo.height, bounds.bottom.toInt())
        val radius = (length / 90).roundToInt().coerceIn(2, 8)
        if (w <= 2 * radius || end - top <= 2 * radius) return false

        // Sample each cheek separately to adapt to skin tone and mixed light.
        // A chroma mismatch reduces the effect on hair, makeup and occlusions.
        fun cheek(side: Int): Pair<Int,Int>? {
            val rg = IntArray(25)
            val bg = IntArray(25)
            var count = 0
            for (j in -2..2) for (i in -2..2) {
                val x = side * .58f + i * .04f
                val y = .49f + j * .04f
                val px = (ox + sign * (dx * x - dy * y)).roundToInt()
                val py = (oy + sign * (dy * x + dx * y)).roundToInt()
                if (px !in start until start + w || py !in top until end) continue
                val rgb = photo.getPixel(px, py)
                val g = rgb shr 8 and 255
                rg[count] = (rgb shr 16 and 255) - g
                bg[count++] = (rgb and 255) - g
            }
            if (count < 9) return null
            rg.sort(0, count)
            bg.sort(0, count)
            return rg[count / 2] to bg[count / 2]
        }
        val negative = cheek(-1)
        val positive = cheek(1)
        if (negative == null && positive == null) return false
        val texture = model?.texture(photo, ox, oy, dx * sign, dy * sign)

        // A ring of original rows keeps the filter independent of scan direction.
        val rows = Array(radius * 2 + 1) { IntArray(w) }
        for (i in 0 until rows.lastIndex) photo.getPixels(rows[i],0,w,start,top+i,w,1)
        val output = IntArray(w)
        var changed = false
        for (y in top + radius until end - radius) {
            fun row(offset: Int) = rows[(y - top + offset) % rows.size]
            val up = row(-radius)
            val down = row(radius)
            val line = row(0)
            val above = row(-1)
            val below = row(1)
            photo.getPixels(down,0,w,start,y+radius,w,1)
            line.copyInto(output)
            var dirty = false
            for (x in radius until w - radius) {
                val xx = start + x - ox
                val yy = y - oy
                val horizontal = xx * ux + yy * uy
                val vertical = yy * ux - xx * uy
                // Three feathered lobes cover the cheeks and forehead only.
                // Keep clear of the eyes, brows, nose, mouth and hairline.
                val forehead = vertical < -.42f
                if (!forehead && (vertical < .23f || vertical > lips - .20f ||
                        (abs(horizontal - noseX) < .28f && vertical < noseY + .22f))) continue
                val tx = if (forehead) horizontal / .61f else (abs(horizontal) - .58f) / .34f
                val ty = if (forehead) (vertical + .63f) / .22f else (vertical - .49f) / .28f
                var edge = 1f - tx * tx - ty * ty
                if (!forehead) edge = min(edge, (lips - .20f - vertical) * 6f)
                if (edge <= 0f) continue
                val skin = (if (horizontal < 0) negative else positive) ?: continue
                val pixel = line[x]
                val g = pixel shr 8 and 255
                val r = pixel shr 16 and 255
                val bChannel = pixel and 255
                if (pixel ushr 24 != 255 || minOf(r,g,bChannel) < 6 || maxOf(r,g,bChannel) > 249) continue
                val mismatch = max(abs(r-g-skin.first), abs(bChannel-g-skin.second))
                if (mismatch >= 36) continue

                val luma = luminance(pixel)
                val n = luminance(above[x])
                val s = luminance(below[x])
                val e = luminance(line[x+1])
                val west = luminance(line[x-1])
                val farN = luminance(up[x])
                val farS = luminance(down[x])
                val farE = luminance(line[x+radius])
                val farW = luminance(line[x-radius])
                val darkest = minOf(luma, minOf(n,s,min(e,west)), minOf(farN,farS,min(farE,farW)))
                val brightest = maxOf(luma, maxOf(n,s,max(e,west)), maxOf(farN,farS,max(farE,farW)))
                // Leave edges and pronounced marks untouched. Keep at least
                // half the local texture even at the maximum setting.
                val detail = (36 - (brightest - darkest)).coerceIn(0,16) / 16f
                if (detail == 0f) continue
                val weight = strength * min(1f, edge * 1.6f) * detail * min(1f, (36-mismatch)/20f)
                val residual8 = n+s+e+west+farN+farS+farE+farW - 8*luma
                // Missing weights or incomplete texture samples retain the 3.4
                // coefficient. The model cannot override any mask or edge veto.
                val gain = if (model == null || texture == null) .45f else {
                    val gradient = abs(n + farN - s - farS) + abs(e + farE - west - farW)
                    model.gain(texture, residual8, brightest - darkest, gradient)
                }
                val delta = (residual8 * .125f * gain * weight).roundToInt().coerceIn(-5,5)
                if (delta == 0) continue
                // Vivid makeup may be as bright as skin. Reject chromatic
                // edges in the support region as well as at the centre.
                val rg = r - g
                val bg = bChannel - g
                if (colorEdge(above[x], rg, bg) || colorEdge(below[x], rg, bg) ||
                    colorEdge(line[x-1], rg, bg) || colorEdge(line[x+1], rg, bg) ||
                    colorEdge(up[x], rg, bg) || colorEdge(down[x], rg, bg) ||
                    colorEdge(line[x-radius], rg, bg) || colorEdge(line[x+radius], rg, bg)) continue
                output[x] = pixel + delta * 0x010101
                dirty = true
            }
            if (dirty) {
                photo.setPixels(output,0,w,start,y,w,1)
                changed = true
            }
        }
        return changed
    }
}
