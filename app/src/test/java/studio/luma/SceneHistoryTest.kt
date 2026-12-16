package studio.luma

import org.junit.Assert.*
import org.junit.Test

class SceneHistoryTest {
    private val history = SceneHistory()
    private fun flat(level: Int) = Scene(IntArray(100) { level * 0x010101 })
    private val dark = flat(57)
    private val lit = flat(135)
    private val hdr = Scene(IntArray(100) { if (it < 50) 0x242424 else 0xeeeeee })
    private val moving = Scene(IntArray(100) { if (it < 50) 0 else 0xffffff },
        IntArray(100) { if (it < 50) 0xffffff else 0 })

    @Test fun firstSampleIsFreshButCannotTriggerHdr() {
        assertEquals(SceneEvidence(), history.snapshot(0))
        history.update(hdr, 0)
        history.update(hdr, 0)
        assertEquals(SceneEvidence(fresh = true), history.snapshot(0))
        history.update(hdr, 600)
        assertEquals(SceneEvidence(fresh = true, steady = true, contrast = true), history.snapshot(600))
        history.update(lit, 1200)
        assertFalse(history.snapshot(1200).contrast)
        history.update(hdr, 1800)
        assertFalse(history.snapshot(1800).contrast)
    }

    @Test fun transientAndAlternatingSignalsNeverStartAMultiFrameCapture() {
        repeat(12) { i ->
            val time = i * 600L
            history.update(if (i % 2 == 0) dark else hdr, time)
            val evidence = history.snapshot(time)
            assertFalse(evidence.dark)
            assertFalse(evidence.contrast)
        }
    }

    @Test fun nightRequiresThreeLowLightFramesAndDropsOnTheFirstBrightFrame() {
        history.update(flat(48), 100)
        history.update(dark, 700)
        assertTrue(history.snapshot(700).steady)
        assertFalse(history.snapshot(700).dark)
        history.update(flat(53), 1300)
        assertTrue(history.snapshot(1300).dark)
        history.update(flat(58), 1900)
        assertFalse(history.snapshot(1900).dark)
        history.update(dark, 2500)
        assertFalse(history.snapshot(2500).dark)
    }

    @Test fun motionImmediatelyVetoesHdrAndRestartsTheCooldown() {
        history.update(hdr, 0)
        history.update(hdr, 600)
        history.update(moving, 1200)
        assertEquals(SceneEvidence(fresh = true, motion = true), history.snapshot(1200))
        history.update(hdr, 1800)
        history.update(moving, 2400)
        history.update(hdr, 3000)
        history.update(hdr, 3600)
        assertEquals(SceneEvidence(fresh = true, motion = true), history.snapshot(4199))
        assertEquals(SceneEvidence(fresh = true, steady = true, contrast = true), history.snapshot(4200))
    }

    @Test fun motionClearsNightEvidenceAndRequiresNewSamples() {
        repeat(3) { history.update(dark, it * 600L) }
        assertTrue(history.snapshot(1200).dark)
        history.update(moving, 1800)
        history.update(dark, 2600)
        history.update(dark, 3400)
        assertFalse(history.snapshot(3600).motion)
        assertFalse(history.snapshot(3600).dark)
        history.update(dark, 4000)
        assertTrue(history.snapshot(4000).dark)
    }

    @Test fun gyroBetweenFramesBreaksNightStreakAndPreservesRecentFaceCheck() {
        repeat(3) { history.update(dark, it * 600L) }
        history.observeFace(true, 1250)
        assertTrue(history.snapshot(1250).dark)
        history.recordMotion(1300)
        assertEquals(SceneEvidence(fresh = true, motion = true, face = true, facesChecked = true),
            history.snapshot(1300))
        history.update(dark, 2100)
        history.update(dark, 2900)
        assertTrue(history.snapshot(3100).steady)
        assertFalse(history.snapshot(3100).dark)
        history.update(dark, 3500)
        assertTrue(history.snapshot(3500).dark)
    }

    @Test fun stillLookingFramesDuringShakeKeepHdrAndAdviceOnHold() {
        val spacing = BracketSpacing(1f, 1.5f)
        history.update(hdr, 0, -1, spacing)
        history.update(hdr, 600, -1, spacing)
        assertTrue(history.snapshot(600).contrast)
        history.recordMotion(700)
        repeat(3) { history.update(hdr, 1200 + it * 600L, -1, spacing, shaking = true) }
        assertEquals(SceneEvidence(fresh = true, motion = true), history.snapshot(2500))
        history.update(hdr, 3000, 1, spacing)
        history.update(hdr, 3600, 1, spacing)
        assertEquals(SceneEvidence(fresh = true, motion = true), history.snapshot(4199))
        assertEquals(SceneEvidence(fresh = true, steady = true, contrast = true,
            spacing = spacing, meterAdvice = 1), history.snapshot(4200))
    }

    @Test fun gyroDoesNotRefreshPreviewOrReviveExpiredFaceEvidence() {
        history.update(lit, 0)
        history.observeFace(true, 50)
        history.recordMotion(800)
        assertEquals(SceneEvidence(), history.snapshot(1001))
        history.recordMotion(1200)
        assertEquals(SceneEvidence(), history.snapshot(1200))
        history.update(lit, 1300)
        assertEquals(SceneEvidence(fresh = true, motion = true), history.snapshot(1300))
    }

    @Test fun recentFaceSurvivesOneMissAndExpiresIndependentlyOfLight() {
        history.update(dark, 0)
        history.observeFace(true, 50)
        repeat(4) { history.update(dark, (it + 1) * 600L) }
        history.observeFace(false, 2410)
        val recent = history.snapshot(2449)
        assertTrue(recent.face)
        assertTrue(recent.dark)
        assertFalse(history.snapshot(2450).face)
        history.observeFace(true, 2500)
        assertTrue(history.snapshot(2501).face)
    }

    @Test fun staleSampleAndDelayedFaceResultCannotBridgeAGap() {
        history.update(hdr, 0)
        history.update(hdr, 600)
        history.observeFace(true, 900)
        assertTrue(history.snapshot(1600).contrast)
        assertEquals(SceneEvidence(), history.snapshot(1601))
        history.observeFace(true, 1650)
        history.update(hdr, 1800)
        assertEquals(SceneEvidence(fresh = true), history.snapshot(1800))
    }

    @Test fun explicitResetAndClockRestartDiscardAllSignals() {
        history.update(moving, 3000)
        history.observeFace(true, 3100)
        history.reset()
        history.observeFace(true, 3150)
        assertEquals(SceneEvidence(), history.snapshot(3200))
        history.update(hdr, 3300)
        assertEquals(SceneEvidence(fresh = true), history.snapshot(3300))
        history.update(hdr, 100)
        assertEquals(SceneEvidence(fresh = true), history.snapshot(100))
    }
}
