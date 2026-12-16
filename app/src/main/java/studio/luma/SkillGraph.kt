package studio.luma

import studio.luma.Skill.*

internal fun softwareCopy(mode: Mode, deviceProcessing: Boolean, enhance: Boolean) =
    !deviceProcessing && mode != Mode.PRO && (mode != Mode.AUTO || enhance)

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
    val look: Look? = null,
    val coaching: Boolean = true,
    val tapPriority: Boolean = false,
    val supportsFastAe: Boolean = false
)

internal enum class Skill(val label: String) {
    STEADY("Stable preview"), DARK("Low light"), CONTRAST("Backlight"), FACE("Recent face"),
    DEVICE("Device processing"), RAW("RAW + JPEG"), SOFTWARE("Luma processing"), FLASH("Flash"),
    MOTION("Motion protection"), METER("Face metering"), COACH("Framing coach"),
    HDR("HDR bracket"), NIGHT("Night stack"), MERGED("Frames combined"), MASK("Person mask"), DEPTH("AI depth"),
    TONE("Tone mapping"), DENOISE("AI noise reduction"), STYLE("Photo style"), DEVELOP("DNG development")
}

internal data class Decision(val skill: Skill, val active: Boolean, val reason: String, val parents: List<Skill>)
data class CaptureNote(val title: String, val detail: String)

/**
 * Evaluate in dependency order. Each rule can only consult earlier decisions.
 * An edge is recorded by the same lookup that reads its value. This also
 * records exclusions such as HDR vetoing Night and device processing vetoing tone.
 */
internal class CapturePlan private constructor(val input: CaptureInputs, val merged: Int?) {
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
            if (!c.device || pro) "A manufacturer extension is not in use." else null
        }
        rule(RAW, "The active Pro camera is configured for RAW and JPEG.") {
            if (!pro || !c.rawBound) "Paired RAW capture is not active." else null
        }
        rule(SOFTWARE, "Luma can process a copy while preserving the original.") {
            when {
                active(DEVICE) -> "The camera has already processed the image."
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
        rule(MOTION, "Recent movement calls for the camera's 30 fps exposure range.") {
            when {
                active(DEVICE) || !photo || !c.supportsFastAe -> "A fixed exposure range is unavailable in this mode."
                !s.fresh || !s.motion -> "No recent movement calls for a faster exposure."
                else -> null
            }
        }
        rule(METER, "Allow face metering when the subject changes position.") {
            when {
                !active(FACE) || !(photo || portrait) -> "No eligible face target."
                c.tapPriority -> "Your focus tap has priority."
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
                c.tapPriority -> "Your focus tap has priority."
                face -> "A recent face could move across the burst."
                !s.facesChecked -> "Auto Night needs a recent face check."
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
        rule(TONE, "Use Luma's tone curve on the processed copy.") {
            val software = active(SOFTWARE)
            val hdr = active(HDR)
            val combined = active(MERGED)
            when {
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
        rule(STYLE, "Apply the selected photo style to the saved copy.") {
            val software = active(SOFTWARE)
            val device = active(DEVICE)
            when {
                pro -> "Pro preserves the camera colours."
                !software && !device -> "Save enhanced copy is off."
                !c.enhance || c.look == null || c.look.strength <= 0f -> "Photo styling is off."
                else -> null
            }
        }
        rule(DEVELOP, "Try to create an extra JPEG from the saved DNG.") {
            if (!active(RAW) || !c.develop) "DNG development is off." else null
        }
        check(graph.size == Skill.entries.size)
    }

    companion object {
        fun evaluate(input: CaptureInputs) = CapturePlan(input, null)
    }

    val bracket get() = if (this[HDR]) candidates else emptyList()
    val frames get() = if (this[NIGHT]) 3 else 1 + bracket.size
    val makeCopy get() = this[SOFTWARE] || this[STYLE]
    val processingMode get() = if (this[NIGHT]) Mode.NIGHT else input.mode
    val style get() = input.look?.takeIf { this[STYLE] }

    /** Resolve contingent skills from actual alignment, never from a new preview. */
    fun afterFusion(accepted: Int): CapturePlan {
        require(accepted in 0 until frames)
        return CapturePlan(input, accepted)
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
