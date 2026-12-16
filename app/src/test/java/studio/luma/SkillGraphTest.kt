package studio.luma

import org.junit.Assert.*
import org.junit.Test
import studio.luma.Skill.*

class SkillGraphTest {
    private val steady = SceneEvidence(fresh = true, steady = true, facesChecked = true)
    private val dark = steady.copy(dark = true)
    private val backlit = steady.copy(contrast = true)
    private val camera = CaptureInputs(Mode.AUTO, scene = dark, autoNight = true, evStep = 1f/3f,
        evRange = -6..6, supportsFastAe = true, blur = .6f, look = Look())
    private fun decide(input: CaptureInputs) = CapturePlan.evaluate(input)

    @Test fun automaticNightIsConservativeAndOptIn() {
        val plan = decide(camera)
        assertTrue(plan[NIGHT])
        assertFalse(plan[HDR])
        assertTrue(plan.bracket.isEmpty())
        assertEquals(3, plan.frames)
        assertEquals(Mode.NIGHT, plan.processingMode)
        assertEquals(Mode.AUTO, plan.input.mode)
        for (blocked in listOf(camera.copy(autoNight=false), camera.copy(flash=true),
            camera.copy(enhance=false), camera.copy(tapPriority=true),
            camera.copy(scene=dark.copy(motion=true)), camera.copy(scene=dark.copy(fresh=false)),
            camera.copy(scene=dark.copy(steady=false)), camera.copy(scene=steady),
            camera.copy(scene=dark.copy(face=true)), camera.copy(scene=dark.copy(facesChecked=false)))) {
            assertEquals(blocked.toString(), 1, decide(blocked).frames)
        }
    }

    @Test fun manualChoicesWinOverSceneAdvice() {
        val moving = dark.copy(steady=false, contrast=true, motion=true)
        val automatic = decide(camera.copy(scene=moving))
        assertEquals(1, automatic.frames)
        assertTrue(automatic[MOTION])
        assertFalse(decide(camera.copy(scene=moving,supportsFastAe=false))[MOTION])
        val forced = decide(camera.copy(hdr=HdrMode.ON,scene=moving))
        assertTrue(forced[HDR])
        assertFalse(forced[NIGHT])
        assertEquals(listOf(-4,4),forced.bracket)
        assertEquals(1, decide(camera.copy(hdr=HdrMode.ON, flash=true, scene=backlit)).frames)
        assertEquals(1, decide(camera.copy(hdr=HdrMode.ON, evRange=0..0)).frames)
        val explicit = decide(camera.copy(mode=Mode.NIGHT,autoNight=false,scene=moving))
        assertEquals(3, explicit.frames)
        assertFalse(explicit[MOTION])
        assertTrue(explicit[NIGHT])
    }

    @Test fun alignmentOutcomeControlsDownstreamSkillsAndExplanation() {
        val initial = decide(camera.copy(scene=dark.copy(contrast=true)))
        assertTrue(initial[HDR])
        assertFalse(initial[NIGHT])
        assertFalse(initial[TONE])
        assertFalse(initial[DENOISE])
        val success = initial.afterFusion(1)
        assertTrue(success[MERGED])
        assertFalse(success[TONE])
        assertFalse(success[DENOISE])
        assertTrue(success[STYLE])
        val fallback = initial.afterFusion(0)
        assertSame(initial.input, fallback.input)
        assertFalse(fallback[MERGED])
        assertTrue(fallback[TONE])
        assertTrue(fallback[DENOISE])
        assertTrue(fallback.notes("Saved").any { "first exposure" in it.detail })
        assertTrue(success.notes("Saved").any { "Combined 2" in it.detail })
        val night = decide(camera).afterFusion(2)
        assertTrue(night[MERGED] && night[TONE] && night[DENOISE])
        assertFalse(decide(camera.copy(denoise=false)).afterFusion(2)[DENOISE])
        assertThrows(IllegalArgumentException::class.java) { night.afterFusion(3) }
    }

    @Test fun portraitAndManualFocusRespectDepthAndFaceGuards() {
        val portrait = camera.copy(mode=Mode.PORTRAIT,scene=dark.copy(face=true))
        val p = decide(portrait)
        assertTrue(p[METER] && p[MASK] && p[DEPTH] && p[COACH])
        assertFalse(decide(portrait.copy(tapPriority=true))[METER])
        assertFalse(decide(portrait.copy(depthBudget=false))[DEPTH])
        assertFalse(decide(portrait.copy(depth=false))[DEPTH])
        assertFalse(decide(portrait.copy(blur=0f))[MASK])
        assertFalse(decide(portrait.copy(coaching=false))[COACH])
        assertTrue(p.notes("Saved",ProcessingTrace().apply { maskUsed = true })
            .any { "Depth was unavailable" in it.detail })
    }

    @Test fun graphIsTopologicalAndIncompatibleActionsNeverCoexist() {
        // Include impossible input combinations to test defensive mode and device boundaries.
        for (mode in Mode.entries) for (policy in HdrMode.entries) for (bits in 0..255) {
            fun on(bit: Int) = bits and (1 shl bit) != 0
            val input = camera.copy(mode=mode, device=on(0), rawBound=on(1), develop=true,
                enhance=on(2), flash=on(3), hdr=policy, denoise=on(4),
                scene=dark.copy(contrast=on(5),motion=on(6),face=on(7)))
            val p = decide(input)
            val seen = mutableSetOf<Skill>()
            for (node in p.decisions) {
                assertTrue(node.reason.isNotBlank())
                assertTrue(seen.containsAll(node.parents))
                assertTrue(seen.add(node.skill))
            }
            assertEquals(Skill.entries.toSet(), seen)
            assertTrue(p.frames in 1..3)
            assertFalse(p[HDR] && p[NIGHT])
            assertFalse(p[FLASH] && p.frames > 1)
            assertFalse(p[DEPTH] && !p[MASK])
            assertFalse(p[DEVELOP] && !p[RAW])
            assertFalse(p[RAW] && (p.makeCopy || p.frames > 1))
            if (mode == Mode.PRO) {
                assertTrue(!p.makeCopy && !p[FLASH] && !p[METER] && !p[COACH] && !p[MOTION])
                assertEquals(input.rawBound,p[RAW])
            }
            if (p[DEVICE]) assertTrue(!p[SOFTWARE] && !p[MASK] && !p[DENOISE] && p.frames == 1)
            if (p[DENOISE]) assertTrue(p[TONE] && input.denoise)
            assertEquals(p[SOFTWARE] || p[EDITS],p.makeCopy)
        }
    }

    @Test fun newFacesAndPreviewResetsDoNotChangeAFrozenShot() {
        val history = SceneHistory()
        fun low() = Scene(IntArray(100) { 0x151515 })
        fun at(t: Long) = decide(camera.copy(scene = history.snapshot(t)))
        for (i in 0..2) {
            history.update(low(),600L*i)
            history.observeFace(false,600L*i)
            assertEquals(if (i < 2) 1 else 3, at(i*600L).frames)
        }
        val frozen = at(1200)
        history.observeFace(true,1250)
        assertEquals(1, at(1251).frames)
        history.reset()
        assertEquals(1, at(1252).frames)
        assertEquals(3, frozen.frames)
        assertEquals(Mode.NIGHT, frozen.afterFusion(0).processingMode)
    }
}
