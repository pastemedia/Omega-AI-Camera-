package studio.luma

import org.junit.Assert.*
import org.junit.Test
import studio.luma.Skill.*

class EditDecisionTest {
    private val muted = IntArray(100) { if (it < 50) 0x595959 else 0xb5b5b5 }
    private val portrait = Look(PhotoStyle.PORTRAIT, .65f, .5f, PhotoFilter.AUTO, .75f)
    private val preview = SceneEvidence(fresh = true, steady = true, face = true, facesChecked = true)

    @Test fun photoEvidenceOverridesThePreviewAndGatesRetouch() {
        val plan = CapturePlan.evaluate(CaptureInputs(Mode.AUTO, scene = preview, look = portrait)).afterFusion(0)
        assertTrue(plan[FACE] && plan[CHECK_FACES] && plan[AUTO_FILTER])
        assertFalse(plan[RETOUCH] || plan[FILTER])
        val gone = plan.afterPhoto(muted, 0)
        assertFalse(gone[RETOUCH])
        assertTrue(gone.reason(RETOUCH).contains("No face"))
        assertEquals(PhotoFilter.CHROME, gone.filter)
        val present = plan.afterPhoto(muted, 1)
        assertTrue(present[PHOTO_FACE] && present[RETOUCH])
        assertFalse(present[FILTER])
        assertTrue(present.reason(FILTER).contains("skin"))
        val unknown = plan.afterPhoto(muted, null)
        assertFalse(unknown[FILTER] || unknown[RETOUCH])
        assertTrue(unknown[STYLE])
        assertTrue(unknown.reason(FILTER).contains("unavailable"))
        assertThrows(IllegalArgumentException::class.java) { plan.afterPhoto(muted, -1) }
        val noPreview = CapturePlan.evaluate(CaptureInputs(Mode.NIGHT, look = portrait))
            .afterFusion(2).afterPhoto(muted, 2)
        assertTrue(!noPreview[FACE] && noPreview[RETOUCH] && noPreview[MERGED])
    }

    @Test fun explicitEditsAreIndependentOfToneDenoiseOrAnotherExposure() {
        val solo = Look(strength = 0f, filter = PhotoFilter.NOIR)
        val review = CapturePlan.forEdit(solo)
        assertTrue(review[EDITS] && review[FILTER] && review.makeCopy)
        assertEquals(PhotoFilter.NOIR, review.filter)
        for (s in listOf(STYLE, RETOUCH, CHECK_FACES, AUTO_FILTER, MASK, DEPTH, TONE, DENOISE,
            DEVICE, SOFTWARE, FLASH, RAW, HDR, NIGHT, DEVELOP, COACH, METER)) assertFalse(s.name, review[s])
        val hdr = CapturePlan.evaluate(CaptureInputs(Mode.AUTO, hdr = HdrMode.ON, evStep = .5f,
            evRange = -6..6, look = solo)).afterFusion(1)
        assertTrue(hdr[MERGED] && hdr[FILTER] && !hdr[TONE] && !hdr[DENOISE])
        val manual = CapturePlan.forEdit(solo.copy(retouch = .4f)).afterPhoto(muted, null)
        assertTrue(manual[FILTER] && !manual[RETOUCH])
    }

    @Test fun allModesRespectEditSwitchesAndFilterTypes() {
        // 5 modes × 9 filter controls × 32 switch combinations × 3 detector outcomes.
        for (mode in Mode.entries) for (filter in PhotoFilter.entries) for (bits in 0..31) {
            fun on(index: Int) = bits and (1 shl index) != 0
            val recipe = Look(strength = if (on(2)) .6f else 0f, retouch = if (on(3)) .4f else 0f,
                filter = filter, filterStrength = if (on(4)) .5f else 0f)
            val plan = CapturePlan.evaluate(CaptureInputs(mode, device = on(0), enhance = on(1),
                rawBound = true, look = recipe)).afterFusion(0)
            for (count in listOf(null, 0, 1)) {
                val current = plan.afterPhoto(muted, count)
                val enabled = mode != Mode.PRO && mode != Mode.VIDEO && on(1)
                assertEquals(enabled && recipe.hasEdits, current[EDITS])
                assertEquals(enabled && recipe.hasStyle, current[STYLE])
                assertEquals(enabled && recipe.hasRetouch && count == 1, current[RETOUCH])
                val manual = recipe.hasFilter && filter != PhotoFilter.AUTO
                val automatic = recipe.hasFilter && filter == PhotoFilter.AUTO
                assertEquals(enabled && automatic, current[AUTO_FILTER])
                assertEquals(enabled && (automatic || recipe.hasRetouch), current[CHECK_FACES])
                assertEquals(enabled && (manual || (automatic && count == 0)), current[FILTER])
                assertEquals(current[SOFTWARE] || current[EDITS], current.makeCopy)
                assertEquals(current[FILTER], current.filter != null)
                assertEquals(plan.frames, current.frames)
                val seen = mutableSetOf<Skill>()
                for (node in current.decisions) {
                    assertTrue(seen.containsAll(node.parents))
                    assertTrue(seen.add(node.skill))
                    assertTrue(node.reason.isNotBlank() && !node.reason.contains("null"))
                }
            }
        }
    }
}
