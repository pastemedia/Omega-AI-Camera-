package studio.luma

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import studio.luma.Skill.*

/** Generate the offline explainer from production graph evaluations, without a second policy in JS. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DecisionReportTest {
    @Test fun exportEvaluatedScenes() {
        val steady = SceneEvidence(fresh=true, steady=true, facesChecked=true)
        val dark = steady.copy(dark=true)
        val light = steady.copy(contrast=true)
        val face = dark.copy(face=true)
        val camera = CaptureInputs(Mode.AUTO, scene=steady, evStep=1f/3f, evRange=-6..6, autoNight=true,
            supportsFastAe=true, look=Look(), blur=.58f)
        val scenes = JSONArray()
        fun scene(title: String, context: String, input: CaptureInputs, focus: Skill,
                  accepted: Int = 0, expected: Boolean = true, faces: Int? = null,
                  samples: IntArray = intArrayOf(), review: Boolean = false) {
            val capture = if (review) CapturePlan.forEdit(checkNotNull(input.look))
                else CapturePlan.evaluate(input).afterFusion(accepted)
            val p = capture.afterPhoto(samples, faces)
            assertEquals(title,expected,p[focus])
            val nodes = JSONArray()
            for (d in p.decisions) {
                nodes.put(JSONObject().put("id",d.skill.name).put("label",d.skill.label)
                    .put("reason",d.reason).put("active",d.active)
                    .put("parents",JSONArray(d.parents.map { it.name })))
            }
            val result = when {
                focus == METER && input.focusLocked -> p.reason(METER)
                focus == MOTION && input.motionShutter != null ->
                    p.notes("Saved").first { it.title == "Motion protection" }.detail
                focus == SPACING -> p.notes("Saved").first { it.title == "HDR spacing" }.detail
                focus == BALANCE || focus == EXPOSURE || focus == SOFT -> p.reason(focus)
                focus == RETOUCH -> p.reason(RETOUCH)
                focus == FILTER -> p.reason(FILTER)
                focus == STYLE -> p.reason(STYLE)
                p[RAW] -> "RAW + JPEG, with optional DNG development."
                p[DEVICE] -> "Use ${p.effect} and skip Luma burst processing."
                p.frames > 1 && accepted == 0 -> "Use the first exposure and check its noise level."
                p[HDR] -> "Merge ${accepted+1} exposures. Skip extra tone and noise processing."
                p[NIGHT] -> "Combine ${accepted+1} frames, then assess the remaining noise."
                p[DEPTH] -> "Try the person mask and depth model before blurring the background."
                p[MASK] -> "Use the person mask alone to preserve memory."
                p[FLASH] -> "Request flash and take one exposure."
                p[MOTION] -> "Take one exposure and request the fast exposure range."
                p[METER] -> "Enable face metering and use one exposure."
                else -> "Take one exposure and check its noise level."
            }
            scenes.put(JSONObject().put("title",title).put("context",context).put("result",result)
                .put("focus",focus.name).put("nodes",nodes))
        }
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val meter = checkNotNull(MeterModel.load(app))
        val bracket = checkNotNull(BracketModel.load(app))
        val high = IntArray(72*96) { (170 + it%80) * 0x010101 }
        val mixed = IntArray(72*96) { (it%256) * 0x010101 }
        val over = camera.copy(scene = steady.copy(meterAdvice = meter.predict(high)))
        scene("Protect highlights", "Two bright, steady samples agree. The camera supports exposure adjustment.",
            over, EXPOSURE)
        scene("Soft light", "Enhanced photo with automatic brightness and grain control. Preserve the original JPEG.",
            camera.copy(scene=dark,softLight=true,autoNight=false), SOFT)
        scene("Keep manual exposure", "The same bright scene with a manual exposure offset.",
            over.copy(baseEv=1), EXPOSURE, expected=false)
        scene("Adaptive HDR spacing", "Auto HDR is eligible. The histogram spans deep shadows and highlights.",
            camera.copy(scene=light.copy(spacing=bracket.predict(mixed))), SPACING, 2)
        scene("Balance a JPEG", "Auto balance is enabled in review. Face retouch and style are off.",
            camera.copy(look=Look(strength=0f, balance=.6f)), BALANCE, review=true)
        val portrait = camera.copy(mode = Mode.PORTRAIT, scene = face,
            look = Look(PhotoStyle.PORTRAIT, .6f, retouch = .4f))
        scene("Portrait retouch", "Retouch is at 40%. A face is present in the captured portrait.",
            portrait, RETOUCH, faces = 1)
        scene("Subject moved away", "The preview showed a face. The actual photograph no longer contains one.",
            camera.copy(scene = face, look = Look(retouch = .4f)), RETOUCH, faces = 0, expected = false)
        val auto = camera.copy(look = Look(strength = 0f, filter = PhotoFilter.AUTO))
        scene("Cool indoor light", "Auto filter is on. Most neutral surfaces have a blue cast.",
            auto, FILTER, samples = IntArray(100) { 0x8593a1 }, faces = 0)
        val muted = IntArray(100) { if (it < 50) 0x595959 else 0xb5b5b5 }
        scene("Muted landscape", "Muted midtones, a narrow tonal range and no faces.",
            auto, FILTER, samples = muted, faces = 0)
        scene("Protect skin tones", "The same range of tones, with a face in the photograph.",
            auto, FILTER, samples = muted, faces = 1, expected = false)
        scene("Edit a Pro JPEG", "You selected Noir after capture. The original JPEG and DNG stay unchanged.",
            camera.copy(look = Look(strength = 0f, filter = PhotoFilter.NOIR)), FILTER, review = true)
        scene("Combine style and filter", "A Film recipe followed by Sepia. No retouching is requested.",
            camera.copy(look = Look(PhotoStyle.FILM, .6f, filter = PhotoFilter.SEPIA)), STYLE)
        scene("Steady night scene", "Auto Night is on. Three dark samples, no detected face, flash off.",
            camera.copy(scene=dark), NIGHT, 2)
        scene("Person in low light", "Same light, with a face detected recently.",
            camera.copy(scene=face), NIGHT, expected=false)
        scene("Moving subject", "Recent movement and a compatible 30 fps exposure range.",
            camera.copy(scene=SceneEvidence(fresh=true,motion=true)), MOTION)
        scene("Backlit window", "A steady high-contrast scene. Both extra exposures align.",
            camera.copy(scene=light), HDR, 2)
        scene("HDR fallback", "The same window, but neither extra frame can be aligned.",
            camera.copy(scene=light), DENOISE)
        scene("Flash overrides HDR", "The photographer requested both flash and Luma HDR.",
            camera.copy(scene=light, flash=true, hdr=HdrMode.ON), FLASH)
        scene("Portrait with depth", "Portrait blur is enabled and there is enough memory.",
            camera.copy(mode=Mode.PORTRAIT,scene=face), DEPTH)
        scene("Portrait with limited memory", "Portrait blur is enabled on a low-memory phone.",
            camera.copy(mode=Mode.PORTRAIT,scene=face,depthBudget=false), DEPTH, expected=false)
        scene("Phone HDR", "The camera is already using its own HDR extension.",
            camera.copy(scene=light,device=true), DEVICE)
        scene("Manual RAW capture", "Pro mode with RAW + JPEG and DNG development enabled.",
            camera.copy(mode=Mode.PRO,rawBound=true,develop=true), DEVELOP)
        scene("Preview just opened", "Photo mode has no recent observations. Automatic bursts wait.",
            camera.copy(scene=SceneEvidence()), STEADY, expected=false)
        scene("Locked focus", "You held a subject until focus was confirmed. A new face enters the frame.",
            camera.copy(scene=face, focusLocked=true), METER, expected=false)
        scene("Camera shake", "The phone moved between preview frames. The last reading was 1/60 s at ISO 200.",
            camera.copy(scene=light.withShake(true), supportsMotionShutter=true,
                motionShutter=MotionShutter(4_166_667,800)), MOTION)
        val template = File("../tools/decision-viewer.html").readText()
        val marker = "__TRACES_JSON__"
        assertTrue(marker in template)
        val json = scenes.toString().replace("<","\\u003c")
        val report = File("build/reports/luma-decisions.html")
        report.parentFile?.mkdirs()
        report.writeText(template.replace(marker,json))
        assertEquals(25, JSONArray(json).length())
    }
}
