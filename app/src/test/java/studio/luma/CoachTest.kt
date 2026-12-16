package studio.luma

import org.junit.Assert.*
import org.junit.Test

class CoachTest {
    private val blank = IntArray(72 * 96) { 0x606060 }
    private val edgeSubject = IntArray(72 * 96) {
        if (it % 72 in 4..16 && it / 72 in 58..71) 0xffffff else 0x606060
    }

    @Test fun centeredPortraitAndFlatFrameAreQuiet() {
        assertNull(framingTip(blank, FaceBox(.32f, .12f, .68f, .55f)))
        assertNull(framingTip(blank, null))
        assertNull(framingTip(IntArray(72 * 96) { if (it < 72 * 40) 0 else 0xffffff }, null))
    }

    @Test fun faceTakesPriorityOverImageEdges() {
        val clipped = framingTip(edgeSubject, FaceBox(.35f, -.02f, .6f, .25f))
        assertEquals("Leave room above the head", clipped?.text)
        val low = framingTip(edgeSubject, FaceBox(.35f, .5f, .65f, .74f))
        assertEquals(.5f, low!!.x!!, .001f)
        assertEquals(1f/3, low.y!!, .001f)
        assertNull(framingTip(edgeSubject, FaceBox(.34f, .15f, .66f, .49f)))
    }

    @Test fun suggestsNearestThirdForIsolatedSubject() {
        val tip = framingTip(edgeSubject, null)!!
        assertEquals(1f/3, tip.x!!, .001f)
        assertEquals(2f/3, tip.y!!, .001f)
        val mirrored = framingTip(edgeSubject.reversedArray(), null)!!
        assertEquals(2f/3, mirrored.x!!, .001f)
        assertEquals(1f/3, mirrored.y!!, .001f)
    }

    @Test fun motionOrDarknessDismissesAdviceUntilSettled() {
        val frame = SteadyFrame()
        val scene = Scene(edgeSubject)
        assertNull(frame.update(edgeSubject, scene, null))
        val tip = frame.update(edgeSubject, scene, null)
        assertNotNull(tip)
        assertEquals(tip, chooseCoachTip(frame.steady, tip, 8f))
        val dark = IntArray(72 * 96)
        assertNull(frame.update(edgeSubject, Scene(edgeSubject, dark), null))
        assertFalse(frame.steady)
        assertNull(frame.update(edgeSubject, scene, null))
        assertNull(frame.update(dark, Scene(dark), null))
        assertFalse(frame.steady)
    }

    @Test fun levelGuidanceOnlyForModerateTiltAndSteadyFrame() {
        assertNull(chooseCoachTip(false, null, 10f))
        assertNull(chooseCoachTip(true, null, 1f))
        assertNull(chooseCoachTip(true, null, 35f))
        assertEquals("Level the phone", chooseCoachTip(true, null, -8f)?.text)
    }
}
