package studio.luma

import studio.luma.Skill.*
import kotlin.math.roundToInt

/** Facts recorded on the image worker only. They never enter the JPEG or shared intent. */
internal class ProcessingTrace {
    var maskUsed = false
    var blurSkipped = false
    var depthUsed = false
    var noiseChecked = false
    var noiseUnavailable = false
    var filtered = false
    var softLight: SoftLight? = null
    val edits = EditTrace()
}

internal fun CapturePlan.notes(result: String, processed: ProcessingTrace? = null): List<CaptureNote> = buildList {
    fun note(title: String, detail: String) { add(CaptureNote(title, detail)) }
    when {
        this@notes[RAW] -> note("Pro · RAW + JPEG", reason(RAW))
        input.mode == Mode.PRO -> note("Pro", "Luma kept the camera JPEG without automatic edits.")
        this@notes[DEVICE] -> note(if (input.mode == Mode.AUTO) "Device HDR" else "Device ${input.mode.title}",
            "The camera processed the original JPEG. Luma skipped its own burst.")
        this@notes[HDR] -> note("Luma HDR", reason(HDR))
        this@notes[NIGHT] -> note(if (input.mode == Mode.AUTO) "Auto Night" else "Night", reason(NIGHT))
        input.mode == Mode.PORTRAIT -> note("Portrait", if (this@notes[MASK])
            "You requested background blur. Luma looked for a person in the frame."
            else "Background blur was set to zero.")
        else -> note("Single exposure", when {
            this@notes[FLASH] -> reason(FLASH)
            !this@notes[SOFTWARE] -> reason(SOFTWARE)
            input.scene.motion -> "Recent movement could cause double edges across multiple frames."
            input.autoNight && input.scene.dark && input.hdr != HdrMode.ON -> reason(NIGHT)
            input.hdr != HdrMode.OFF -> reason(HDR)
            input.autoNight -> reason(NIGHT)
            else -> "Automatic multi-frame capture was off."
        })
    }
    if (this@notes[SPACING]) {
        val offsets = bracket.joinToString(" and ") {
            "%+.2f EV".format(java.util.Locale.ROOT, (it-input.baseEv)*input.evStep)
        }
        note("HDR spacing", "The model planned $offsets relative to your exposure, within the camera’s limits.")
    }
    if (input.focusLocked) note("Focus", "Autofocus locked on your selected point. Exposure remained independent.")
    else if (input.tapPriority) note("Focus", "Your focus choice took priority over automatic face metering.")
    if (this@notes[MOTION]) {
        val shutter = input.motionShutter
        note("Motion protection", when {
            shutter != null -> "Requested a shorter exposure of 1/${(1e9 / shutter.timeNs).roundToInt()} s at ISO ${shutter.iso}."
            input.supportsFastAe -> "Requested the 30 fps exposure range to limit motion blur."
            else -> "Movement detected. Kept the camera’s automatic exposure."
        })
    }
    if (merged != null && frames > 1) {
        note("Frame selection", when {
            merged == 0 -> "No additional frame was usable. Processing continued with the first exposure."
            this@notes[HDR] -> "Combined ${merged + 1} exposures using HDR fusion."
            else -> "Combined ${merged + 1} aligned frames before adjusting shadows."
        })
    }
    if (processed != null) {
        if (processed.blurSkipped) note("Portrait blur",
            "Luma could not separate a person from the background, so it skipped blur.")
        if (processed.maskUsed) note("Portrait blur", when {
            processed.depthUsed -> "Luma used a person mask and estimated depth."
            this@notes[DEPTH] -> "Depth was unavailable. Luma kept the person mask."
            else -> reason(DEPTH)
        })
        if (processed.noiseChecked) note("AI noise reduction", when {
            processed.noiseUnavailable -> "Luma could not run the noise check and skipped filtering."
            processed.filtered -> "Luma applied its learned filter before colour grading."
            else -> "Luma skipped smoothing because noise was low or fine texture needed protection."
        })
        if (this@notes[SOFT]) {
            val light = processed.softLight
            if (light == null) note("Soft light", "The model was unavailable. Luma skipped Soft light.")
            else {
                val tone = if (light.lift > 0f) "Lifted midtones and softened contrast." else "Softened contrast."
                val grain = when {
                    !input.denoise -> "Noise reduction was off."
                    light.strength > 0f -> "Reduced grain with an edge-aware filter."
                    else -> "Left fine detail unsmoothed."
                }
                note("Soft light", "$tone $grain")
            }
        }
        addAll(processed.edits.notes)
    }
    note("Saved result", result)
}
