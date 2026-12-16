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
