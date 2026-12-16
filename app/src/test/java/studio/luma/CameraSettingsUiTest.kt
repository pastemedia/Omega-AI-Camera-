package studio.luma

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameraSettingsUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun autoNightIsOptInAndRemembersTheChoiceWhenHidden() {
        with(compose) {
            val lens = runOnUiThread { Lens(activity).apply { restoreCameraSettings() } }
            try {
                runOnUiThread {
                    activity.setContent {
                        MaterialTheme { CameraSettings(lens, rememberGuidePrefs()) {} }
                    }
                }
                fun night() = onNodeWithText("Auto Night")
                night().performScrollTo().assertIsOff().performClick()
                night().assertIsOn()
                onNodeWithText("Why this shot", substring = true).assertExists()
                runOnIdle { lens.softwareHdr = HdrMode.ON }
                night().assertDoesNotExist()
                runOnIdle { lens.softwareHdr = HdrMode.OFF; lens.mode = Mode.NIGHT }
                night().assertDoesNotExist()
                runOnIdle { lens.mode = Mode.AUTO }
                night().performScrollTo().assertIsOn()
                onNodeWithText("Save enhanced copy").performScrollTo().performClick()
                night().assertDoesNotExist()
                runOnIdle {
                    val restored = Lens(activity)
                    try {
                        restored.restoreCameraSettings()
                        assertTrue(restored.autoNight)
                        assertFalse(restored.enhance)
                    } finally {
                        restored.close()
                    }
                }
            } finally {
                runOnUiThread { lens.close() }
            }
        }
    }

    @Test fun noiseReductionPersistsAcrossModesAndCameraSessions() {
        with(compose) {
            val lens = runOnUiThread { Lens(activity).apply { restoreCameraSettings() } }
            try {
                runOnUiThread {
                    activity.setContent {
                        MaterialTheme {
                            CameraSettings(lens, rememberGuidePrefs()) {}
                        }
                    }
                }
                fun noise() = onNodeWithText("AI noise reduction")
                noise().performScrollTo().assertIsOn().performClick()
                noise().assertIsOff()
                onNodeWithText("Save enhanced copy").performScrollTo().performClick()
                noise().assertDoesNotExist()
                runOnIdle { lens.mode = Mode.NIGHT }
                noise().performScrollTo().assertIsOff()
                runOnIdle { lens.mode = Mode.PORTRAIT; lens.busy = true }
                noise().assertIsNotEnabled()
                runOnIdle { lens.busy = false; lens.mode = Mode.PRO }
                noise().assertDoesNotExist()
                runOnIdle {
                    val restored = Lens(activity)
                    try {
                        restored.restoreCameraSettings()
                        assertFalse(restored.denoiseEnabled)
                        assertFalse(restored.enhance)
                    } finally {
                        restored.close()
                    }
                }
            } finally {
                runOnUiThread { lens.close() }
            }
        }
    }

    @Test fun togglesPersistAndAboutRemainsReachableWithoutCameraAccess() {
        with(compose) {
            var dismissed = false
            val lens = runOnUiThread { Lens(activity).apply { restoreCameraSettings() } }
            try {
                runOnUiThread {
                    activity.setContent {
                        MaterialTheme {
                            CameraSettings(lens, rememberGuidePrefs()) { dismissed = true }
                        }
                    }
                }
                onNodeWithText("Grid").performScrollTo().assertIsOff().performClick()
                onNodeWithText("Grid").assertIsOn()
                onNodeWithText("Save enhanced copy").performScrollTo().assertIsOn().performClick()
                onNodeWithText("Save enhanced copy").assertIsOff()
                onNodeWithText("About Luma").performScrollTo().assertIsDisplayed()
                onNodeWithText("Done").performClick()
                runOnIdle {
                    assertTrue(dismissed)
                    assertTrue(GuidePrefs(activity).grid)
                    lens.enhance = true
                    lens.restoreCameraSettings()
                    assertFalse(lens.enhance)
                }
            } finally {
                runOnUiThread { lens.close() }
            }
        }
    }
}
