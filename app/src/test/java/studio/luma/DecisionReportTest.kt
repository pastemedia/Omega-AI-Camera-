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
                  accepted: Int = 0, expected: Boolean = true) {
            val capture = CapturePlan.evaluate(input)
            val p = capture.afterFusion(accepted)
            assertEquals(title,expected,p[focus])
            val nodes = JSONArray()
            for (d in p.decisions) {
                nodes.put(JSONObject().put("id",d.skill.name).put("label",d.skill.label)
                    .put("reason",d.reason).put("active",d.active)
                    .put("parents",JSONArray(d.parents.map { it.name })))
            }
            val result = when {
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
        val template = File("../tools/decision-viewer.html").readText()
        val marker = "__TRACES_JSON__"
        assertTrue(marker in template)
        val json = scenes.toString().replace("<","\\u003c")
        val report = File("build/reports/luma-decisions.html")
        report.parentFile?.mkdirs()
        report.writeText(template.replace(marker,json))
        assertEquals(11, JSONArray(json).length())
    }
}
