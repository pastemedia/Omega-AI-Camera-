package studio.luma

import studio.luma.Skill.*

internal fun softwareCopy(mode: Mode, deviceProcessing: Boolean, enhance: Boolean) =
    !deviceProcessing && mode != Mode.VIDEO && mode != Mode.PRO && (mode != Mode.AUTO || enhance)

/** One immutable snapshot for the entire burst, including any asynchronous work. */
internal data class CaptureInputs(
    val mode: Mode,
    val scene: SceneEvidence = SceneEvidence(),
    val device: Boolean = false,
    val flash: Boolean = false,
    val rawBound: Boolean = false,
    val develop: Boolean = false,
    val enhance: Boolean = true,
    val hdr: HdrMode = HdrMode.AUTO,
    val baseEv: Int = 0,
    val evStep: Float = 0f,
    val evRange: IntRange = IntRange.EMPTY,
    val autoNight: Boolean = false,
    val blur: Float = 0f,
    val depth: Boolean = true,
    val depthBudget: Boolean = true,
    val denoise: Boolean = true,
    val softLight: Boolean = false,
    val look: Look? = null,
    val coaching: Boolean = true,
    val tapPriority: Boolean = false,
    val supportsFastAe: Boolean = false,
    val focusLocked: Boolean = false,
    val supportsMotionShutter: Boolean = false,
    val motionShutter: MotionShutter? = null
)

internal enum class Skill(val label: String) {
    STEADY("Stable preview"), DARK("Low light"), CONTRAST("Backlight"), FACE("Recent face"),
    DEVICE("Device processing"), RAW("RAW + JPEG"), SOFTWARE("Luma processing"), FLASH("Flash"),
    METER("Face metering"), COACH("Framing coach"), HDR("HDR bracket"), MOTION("Motion protection"),
    SPACING("HDR spacing"), NIGHT("Night stack"), EXPOSURE("Exposure advice"), MERGED("Frames combined"), MASK("Person mask"), DEPTH("AI depth"),
    SOFT("Soft light"), TONE("Tone mapping"), DENOISE("AI noise reduction"), DEVELOP("DNG development"),
    EDITS("Edit copy"), CHECK_FACES("Check saved frame"), PHOTO_FACE("Face in photo"),
    RETOUCH("Face retouch"), BALANCE("Auto balance"), STYLE("Photo style"), AUTO_FILTER("Auto filter"), FILTER("Colour filter")
}

/** Derived from the upright photograph. No face locations or pixels are stored in the graph. */
private data class PhotoEvidence(val faceCount: Int?, val suggestion: PhotoFilter)

internal data class Decision(val skill: Skill, val active: Boolean, val reason: String, val parents: List<Skill>)
data class CaptureNote(val title: String, val detail: String)

/**
 * Evaluate in dependency order. Each rule can only consult earlier decisions.
 * An edge is recorded by the same lookup that reads its value. This also
 * records exclusions such as HDR vetoing Night and device processing vetoing tone.
 */
internal class CapturePlan private constructor(
    val input: CaptureInputs,
    val merged: Int?,
    private val editing: Boolean = false,
    private val photoEvidence: PhotoEvidence? = null
) {
    private val graph = linkedMapOf<Skill, Decision>()
    val decisions get() = graph.values.toList()
    operator fun get(skill: Skill) = graph.getValue(skill).active
    fun reason(skill: Skill) = graph.getValue(skill).reason

    private inner class Parents {
        val edges = mutableListOf<Skill>()
        fun active(skill: Skill): Boolean {
            if (skill !in edges) edges.add(skill)
            return graph.getValue(skill).active
        }
    }

    // Rules give the first blocking reason, or null to enable the skill.
    private fun rule(key: Skill, yes: String, block: Parents.() -> String?) {
        check(key !in graph)
        val parents = Parents()
        val no = parents.block()
        graph[key] = Decision(key, no == null, no ?: yes, parents.edges.toList())
    }

    private val candidates = with(input) {
        // Compute physically possible exposures separately from the scene policy.
        exposureOptions(baseEv, evStep, evRange)
    }

    init {
        val c = input
        val s = c.scene
        val photo = c.mode == Mode.AUTO
        val portrait = c.mode == Mode.PORTRAIT
        val pro = c.mode == Mode.PRO
        rule(STEADY, "Successive preview samples were steady.") {
            when {
                !s.fresh -> "No recent preview was available."
                s.motion -> "The preview showed recent movement."
                !s.steady -> "The preview had not settled yet."
                else -> null
            }
        }
        rule(DARK, "Light stayed low for three preview samples.") {
            when {
                !active(STEADY) -> "A stable light reading is unavailable."
                !s.dark -> "Sustained low light was not detected."
                else -> null
            }
        }
        rule(CONTRAST, "Bright and dark areas persisted across two samples.") {
            when {
                !active(STEADY) -> "Contrast needs a stable preview."
                !s.contrast -> "Contrast did not call for multiple exposures."
                else -> null
            }
        }
        rule(FACE, "The preview recently contained a face.") {
            when {
                !s.fresh || !s.facesChecked -> "No recent face check was available."
                !s.face -> "No face was detected in the recent preview."
                else -> null
            }
        }
        rule(DEVICE, "The phone handles ${c.mode.title} processing.") {
            if (!c.device || pro || c.mode == Mode.VIDEO) "A manufacturer extension is not in use." else null
        }
        rule(RAW, "The active Pro camera is configured for RAW and JPEG.") {
            if (!pro || !c.rawBound) "Paired RAW capture is not active." else null
        }
        rule(SOFTWARE, "Luma can process a copy while preserving the original.") {
            when {
                active(DEVICE) -> "The camera has already processed the image."
                editing -> "Review edits leave the capture processing unchanged."
                c.mode == Mode.VIDEO -> "Video uses a separate recording pipeline."
                pro -> "Pro keeps the camera output unchanged."
                !softwareCopy(c.mode, false, c.enhance) -> "Save enhanced copy is off."
                else -> null
            }
        }
        rule(FLASH, "Flash was requested for this exposure.") {
            when {
                active(DEVICE) || !(photo || portrait) -> "Flash is unavailable in this mode."
                !c.flash -> "Flash is off."
                else -> null
            }
        }
        rule(METER, "Allow face metering when the subject changes position.") {
            when {
                !active(FACE) || !(photo || portrait) -> "No eligible face target."
                c.focusLocked -> "Focus is locked at your selected distance."
                c.tapPriority -> "Your focus tap has priority."
                s.motion -> "Let continuous autofocus follow the changing scene."
                else -> null
            }
        }
        rule(COACH, "Framing advice is available when the scene settles.") {
            if (!c.coaching || !(photo || portrait)) "The framing coach is off for this shot." else null
        }
        rule(HDR, if (c.hdr == HdrMode.ON) "You set Luma HDR to On."
            else "A steady, high-contrast scene can benefit from different exposures.") {
            val software = active(SOFTWARE)
            val flash = active(FLASH)
            val contrast = active(CONTRAST)
            when {
                !photo || !software -> "Luma HDR needs Photo mode and an enhanced copy."
                flash -> "Flash calls for a single exposure."
                c.hdr == HdrMode.OFF -> "Luma HDR is off."
                candidates.isEmpty() -> "This exposure setting leaves no usable bracket."
                c.hdr == HdrMode.ON -> null
                !contrast -> if (s.motion) "Movement could cause double edges." else reason(CONTRAST)
                else -> null
            }
        }
        rule(MOTION, "Recent movement calls for shorter exposures where light and hardware allow.") {
            when {
                active(DEVICE) || !(photo || portrait) || editing -> "The active mode controls exposure."
                active(FLASH) -> "Flash has priority."
                active(HDR) -> "The HDR bracket has priority."
                !c.supportsFastAe && !(c.supportsMotionShutter && c.baseEv == 0) -> "Faster exposure is unavailable."
                !s.fresh || !s.motion -> "No recent movement calls for a faster exposure."
                else -> null
            }
        }
        rule(SPACING, "Use the preview histogram to choose separate shadow and highlight exposures.") {
            when {
                !active(HDR) -> "No HDR bracket was requested."
                c.hdr != HdrMode.AUTO -> "Forced HDR retains the standard spacing."
                !active(CONTRAST) || s.spacing == null -> "Use the standard spacing without a reliable estimate."
                else -> null
            }
        }
        rule(NIGHT, if (photo) "The scene stayed dark and steady. No face was detected, so Luma tried three exposures."
            else "You selected Night mode for a three-frame capture.") {
            val software = active(SOFTWARE)
            val hdr = active(HDR)
            val flash = active(FLASH)
            val dark = active(DARK)
            val face = active(FACE)
            when {
                !software -> "Luma stacking needs software processing."
                c.mode == Mode.NIGHT -> null
                !photo || !c.autoNight -> "Auto Night is off for this mode."
                hdr || c.hdr == HdrMode.ON -> "Luma HDR takes priority."
                flash -> "Flash calls for a single exposure."
                !dark -> if (s.motion) "Movement could blur a stack." else reason(DARK)
                c.tapPriority || c.focusLocked -> "Your focus choice has priority."
                face -> "A recent face could move across the burst."
                !s.facesChecked -> "Auto Night needs a recent face check."
                else -> null
            }
        }
        rule(EXPOSURE, if (s.meterAdvice < 0) "Slide down to protect highlights"
            else "Slide up to lift shadows") {
            when {
                !active(COACH) || !photo -> "Exposure advice follows the Photo framing coach."
                !active(STEADY) -> "Wait for a steady preview."
                active(DEVICE) || active(FLASH) || active(HDR) || active(NIGHT) -> "Capture processing has priority."
                active(FACE) || c.tapPriority || c.focusLocked || c.baseEv != 0 -> "Subject metering or your exposure choice has priority."
                s.meterAdvice != -1 && s.meterAdvice != 1 -> "No consistent exposure correction is indicated."
                !c.evStep.isFinite() || c.evStep <= 0f || s.meterAdvice !in c.evRange -> "Exposure adjustment unavailable."
                else -> null
            }
        }
        rule(MERGED, "Combined ${(merged ?: 0) + 1} aligned exposures.") {
            val hdr = active(HDR)
            val night = active(NIGHT)
            when {
                !hdr && !night -> "Only one exposure was requested."
                merged == null -> "Alignment will be checked after capture."
                merged == 0 -> "No extra exposure was usable. Keep the base frame."
                else -> null
            }
        }
        rule(MASK, "Separate the person from the background for Portrait blur.") {
            if (!active(SOFTWARE) || !portrait || c.blur <= 0f) "Software Portrait blur is off." else null
        }
        rule(DEPTH, "Use depth to keep nearby objects in focus.") {
            when {
                !active(MASK) -> "Depth requires a person mask."
                !c.depth -> "AI depth is off."
                !c.depthBudget -> "Memory limits favour the person mask alone."
                else -> null
            }
        }
        rule(SOFT, if (c.denoise) "Adjust midtones and smooth grain according to measured noise and detail."
            else "Adjust midtones with spatial noise reduction switched off.") {
            when {
                editing || pro || c.mode == Mode.VIDEO -> "Automatic photo adjustments are inactive here."
                !c.softLight -> "Soft light is off."
                !c.enhance -> "Automatic edits are off."
                !active(SOFTWARE) && !active(DEVICE) -> "An enhanced copy is unavailable."
                else -> null
            }
        }
        rule(TONE, "Use Luma's tone curve on the processed copy.") {
            val software = active(SOFTWARE)
            val hdr = active(HDR)
            val combined = active(MERGED)
            when {
                active(SOFT) -> "Soft light handles tone and texture in one pass."
                !software -> "No software tone pass is needed."
                hdr && merged == null -> "Wait for the exposure fusion result."
                hdr && combined -> "Exposure fusion already handled tone."
                else -> null
            }
        }
        rule(DENOISE, "Check the remaining noise before applying the learned filter.") {
            when {
                !active(TONE) -> "Noise filtering follows the software tone decision."
                !c.denoise -> "AI noise reduction is off."
                else -> null
            }
        }
        rule(DEVELOP, "Try to create an extra JPEG from the saved DNG.") {
            if (!active(RAW) || !c.develop) "DNG development is off." else null
        }

        // The shutter, preview editor and review editor use the same edit decisions.
        // Camera settings are frozen at capture. An explicit review edit starts
        // from the selected JPEG with its own recipe and no new capture passes.
        val look = c.look
        rule(EDITS, if (editing) "You chose to edit a separate JPEG." else "You requested edits on a copy.") {
            val software = active(SOFTWARE)
            val device = active(DEVICE)
            when {
                c.mode == Mode.VIDEO -> "Video uses a separate recording pipeline."
                pro -> "Pro keeps the camera output unchanged."
                !editing && !software && !device -> "Save enhanced copy is off."
                !c.enhance -> "Photo edits are off."
                look?.hasEdits != true -> "No edits were selected."
                else -> null
            }
        }
        val auto = look?.hasFilter == true && look.filter == PhotoFilter.AUTO
        rule(CHECK_FACES, "Check the actual photo for faces before editing.") {
            when {
                !active(EDITS) -> reason(EDITS)
                !auto && look?.hasRetouch != true -> "These edits do not require a face check."
                else -> null
            }
        }
        rule(PHOTO_FACE, "The detector found a face in the photo.") {
            when {
                !active(CHECK_FACES) -> reason(CHECK_FACES)
                photoEvidence == null -> "Waiting for a face check on the photo."
                photoEvidence.faceCount == null -> "The face check was unavailable."
                photoEvidence.faceCount == 0 -> "No face was detected in this photo."
                else -> null
            }
        }
        rule(RETOUCH, "Soften skin texture inside detected faces and protect facial features.") {
            when {
                !active(EDITS) -> reason(EDITS)
                look?.hasRetouch != true -> "Face retouch is off."
                !active(PHOTO_FACE) -> reason(PHOTO_FACE)
                else -> null
            }
        }
        rule(BALANCE, "Use the learned tone and colour correction at your chosen strength.") {
            when {
                !active(EDITS) -> reason(EDITS)
                look?.hasBalance != true -> "Auto balance is off."
                else -> null
            }
        }
        rule(STYLE, "Apply the selected ${look?.style?.title} style using an adaptive colour recipe.") {
            when {
                !active(EDITS) -> reason(EDITS)
                look?.hasStyle != true -> "Photo styling is off."
                else -> null
            }
        }
        rule(AUTO_FILTER, "Check colour balance and contrast. Use gentler rules when a face is present.") {
            when {
                !active(EDITS) -> reason(EDITS)
                !auto -> "Auto filter is off."
                !active(CHECK_FACES) -> reason(CHECK_FACES)
                else -> null
            }
        }
        val chosen = if (auto) photoEvidence?.suggestion else look?.filter
        val reasonForFilter = when {
            !auto -> "You selected ${chosen?.title}."
            photoEvidence?.faceCount == null -> reason(PHOTO_FACE)
            else -> filterRationale(photoEvidence.suggestion, photoEvidence.faceCount > 0)
        }
        rule(FILTER, if (auto) "${chosen?.title}. $reasonForFilter" else reasonForFilter) {
            when {
                !active(EDITS) -> reason(EDITS)
                look?.hasFilter != true -> "The filter is off."
                active(AUTO_FILTER) -> {
                    active(PHOTO_FACE)
                    if (chosen == null || chosen == PhotoFilter.NONE) reasonForFilter else null
                }
                else -> null
            }
        }
        check(graph.size == Skill.entries.size)
    }

    companion object {
        fun evaluate(input: CaptureInputs) = CapturePlan(input, null)
        fun forEdit(look: Look) = CapturePlan(
            CaptureInputs(Mode.AUTO, look = look.normalized(), coaching = false, hdr = HdrMode.OFF),
            merged = 0, editing = true
        )
    }

    val bracket: List<Int> = when {
        !this[HDR] -> emptyList()
        this[SPACING] -> exposureOptions(input.baseEv, input.evStep, input.evRange, input.scene.spacing).ifEmpty { candidates }
        else -> candidates
    }
    val frames get() = if (this[NIGHT]) 3 else 1 + bracket.size
    val makeCopy get() = this[SOFTWARE] || this[SOFT] || this[EDITS]
    val filter get() = if (!this[FILTER]) null
        else if (this[AUTO_FILTER]) photoEvidence?.suggestion else input.look?.filter

    /** A new frame check is needed even if the preview saw a face. */
    fun afterPhoto(samples: IntArray, faceCount: Int?): CapturePlan {
        require(merged != null && (faceCount == null || faceCount >= 0))
        if (!this[CHECK_FACES]) return this
        val suggestion = if (this[AUTO_FILTER] && faceCount != null)
            recommendFilter(samples, faceCount > 0) else PhotoFilter.NONE
        return CapturePlan(input, merged, editing, PhotoEvidence(faceCount, suggestion))
    }
    val processingMode get() = if (this[NIGHT]) Mode.NIGHT else input.mode
    val style get() = input.look?.takeIf { this[STYLE] }

    /** Resolve contingent skills from actual alignment, never from a new preview. */
    fun afterFusion(accepted: Int): CapturePlan {
        require(accepted in 0 until frames)
        return CapturePlan(input, accepted, editing)
    }

    val effect: String get() = when {
        this[DEVICE] -> if (input.mode == Mode.AUTO) "Device HDR" else "${input.mode.title} • Device"
        this[HDR] -> "HDR • Hold steady"
        this[NIGHT] -> if (input.mode == Mode.AUTO) "Auto Night • Hold steady" else "Night • 3 frames"
        this[DEPTH] -> "Portrait • AI depth"
        input.mode == Mode.PORTRAIT -> "Portrait"
        this[RAW] -> "RAW + JPEG"
        else -> ""
    }
}
