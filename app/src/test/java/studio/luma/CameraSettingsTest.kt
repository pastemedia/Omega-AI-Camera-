package studio.luma

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CameraSettingsTest {
    @Test fun autoNightRequiresEnhancedPhotoWithoutForcedHdr() {
        for (mode in Mode.entries) {
            for (hdr in HdrMode.entries) {
                assertFalse(showAutoNight(mode, softwareCopy(mode, true, true), hdr))
                assertFalse(showAutoNight(mode, softwareCopy(mode, false, false), hdr))
                if (mode != Mode.AUTO) assertFalse(showAutoNight(mode, softwareCopy(mode, false, true), hdr))
            }
        }
        assertFalse(showAutoNight(Mode.AUTO, true, HdrMode.ON))
        assertTrue(showAutoNight(Mode.AUTO, true, HdrMode.AUTO))
        assertTrue(showAutoNight(Mode.AUTO, true, HdrMode.OFF))
    }

    @Test fun softwareCopiesRespectTheCaptureModeAndDeviceProcessing() {
        for (mode in Mode.entries) {
            assertFalse(softwareCopy(mode, deviceProcessing = true, enhance = true))
            assertFalse(softwareCopy(mode, deviceProcessing = true, enhance = false))
        }
        assertFalse(softwareCopy(Mode.PRO, false, true))
        assertFalse(softwareCopy(Mode.PRO, false, false))
        assertFalse(softwareCopy(Mode.AUTO, false, false))
        assertTrue(softwareCopy(Mode.AUTO, false, true))
        for (mode in listOf(Mode.NIGHT, Mode.PORTRAIT)) {
            assertTrue(softwareCopy(mode, false, true))
            assertTrue(softwareCopy(mode, false, false))
        }
    }

    @Test fun deviceCopiesNeedSoftLightAndEnhancementForPhotoNoiseControls() {
        for (mode in listOf(Mode.AUTO, Mode.NIGHT, Mode.PORTRAIT)) {
            assertTrue(showPhotoNoise(mode, true, enhance = true, softLight = true))
            assertFalse(showPhotoNoise(mode, true, enhance = false, softLight = true))
            assertFalse(showPhotoNoise(mode, true, enhance = true, softLight = false))
            assertTrue(showPhotoNoise(mode, false, enhance = true, softLight = false))
        }
        for (mode in listOf(Mode.PRO, Mode.VIDEO)) {
            assertFalse(showPhotoNoise(mode, true, enhance = true, softLight = true))
            assertFalse(showPhotoNoise(mode, false, enhance = true, softLight = true))
        }
    }

    @Test fun framingGuidesPersistIndependently() {
        val context = RuntimeEnvironment.getApplication()
        val guides = GuidePrefs(context)
        assertFalse(guides.grid || guides.horizon || guides.histogram)
        guides.grid = true
        guides.horizon = true
        guides.histogram = true
        val restored = GuidePrefs(context)
        assertTrue(restored.grid && restored.horizon && restored.histogram)
        restored.horizon = false
        val last = GuidePrefs(context)
        assertTrue(last.grid && last.histogram)
        assertFalse(last.horizon)
    }

    @Test fun updatingTheGuidesLeavesCaptureChoicesIntact() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("capture", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("coaching", true).putBoolean("rawEnabled", true).apply()
        GuidePrefs(context).grid = true
        assertTrue(prefs.getBoolean("coaching", false))
        assertTrue(prefs.getBoolean("rawEnabled", false))
    }
}
