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
