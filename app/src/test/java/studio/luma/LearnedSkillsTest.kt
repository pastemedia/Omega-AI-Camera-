package studio.luma

import org.junit.Assert.*
import org.junit.Test
import studio.luma.Skill.*

class LearnedSkillsTest {
    private val spacing = BracketSpacing(.67f, 1.67f)
    private val steady = SceneEvidence(fresh = true, steady = true, meterAdvice = -1)
    private val photo = CaptureInputs(Mode.AUTO, scene = steady, evStep = 1f/3, evRange = -6..6)
    private val contrast = photo.copy(scene = steady.copy(contrast = true, spacing = spacing))

    @Test fun learnedOffsetsOnlyChangeAutoHdrAndRespectTheLens() {
        val p = CapturePlan.evaluate(contrast)
        assertTrue(p[HDR] && p[SPACING] && !p[EXPOSURE])
        assertEquals(listOf(-2,5),p.bracket)
        assertEquals(p.bracket,p.afterFusion(1).bracket)
        assertTrue(p.afterFusion(1).notes("Saved").any { "EV" in it.detail })
        assertEquals(listOf(3),CapturePlan.evaluate(contrast.copy(baseEv = 5)).bracket)
        assertEquals(listOf(-4,4),CapturePlan.evaluate(contrast.copy(hdr = HdrMode.ON)).bracket)
        assertEquals(listOf(-4,4),CapturePlan.evaluate(contrast.copy(scene = steady.copy(contrast=true))).bracket)
        for (input in listOf(contrast.copy(device = true),contrast.copy(flash = true),
            contrast.copy(mode = Mode.PRO),contrast.copy(hdr = HdrMode.OFF))) {
            val plan = CapturePlan.evaluate(input)
            assertFalse(plan[SPACING])
            assertTrue(plan.bracket.isEmpty())
        }
    }

    @Test fun adviceNeedsTwoConsistentFreshReadingsAndYieldsToManualChoices() {
        val history = SceneHistory()
        val frame = Scene(IntArray(72*96) { 0x747474 })
        history.update(frame,0,-1)
        assertEquals(0,history.snapshot(0).meterAdvice)
        history.update(frame,600,1)
        assertEquals(0,history.snapshot(600).meterAdvice)
        history.update(frame,1200,1)
        assertEquals(1,history.snapshot(1200).meterAdvice)
        assertEquals(0,history.snapshot(2201).meterAdvice)
        val p = CapturePlan.evaluate(photo)
        assertTrue(p[EXPOSURE] && "down" in p.reason(EXPOSURE))
        assertEquals(0,p.input.baseEv)
        for (input in listOf(photo.copy(baseEv=1), photo.copy(tapPriority=true),photo.copy(mode=Mode.PRO),
            photo.copy(denoise=false, coaching=false),photo.copy(flash=true),photo.copy(evStep=0f),
            photo.copy(scene=steady.copy(face=true,facesChecked=true)),photo.copy(scene=steady.copy(motion=true)),
            photo.copy(device=true),photo.copy(evRange=0..6))) assertFalse(CapturePlan.evaluate(input)[EXPOSURE])
    }

    @Test fun independentBalanceRespectsCaptureEditPermissions() {
        val recipe = Look(strength = 0f, balance = .6f)
        for (mode in Mode.entries) for (enabled in listOf(false,true)) for (device in listOf(false,true)) {
            val p = CapturePlan.evaluate(photo.copy(mode=mode, enhance=enabled, device=device, look=recipe))
            assertEquals(enabled && mode != Mode.PRO && mode != Mode.VIDEO, p[BALANCE])
            assertFalse(p[RETOUCH] || p[CHECK_FACES] || p[STYLE] || p[FILTER])
            if (p[BALANCE]) assertTrue(p.makeCopy)
        }
    }
}
