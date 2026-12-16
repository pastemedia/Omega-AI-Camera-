package studio.luma

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AboutTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test @Config(qualifiers = "w568dp-h320dp-land-xhdpi")
    fun permissionActionIsVisibleOnALandscapePhone() {
        with(compose) {
            onNodeWithText("Omega Offset Printers").assertIsDisplayed()
            onNodeWithText("Allow camera").assertIsDisplayed()
            onNodeWithText("About Luma").assertIsDisplayed().performClick()
            onNodeWithText("SB Luwang").performScrollTo().assertIsDisplayed()
            onNodeWithText("Done").performClick()
        }
    }

    @Test fun creditsAndExternalWebsiteAreAvailableBeforeCameraAccess() {
        with(compose) {
            onNodeWithText("Omega Offset Printers").assertIsDisplayed()
            onNodeWithText("About Luma").performScrollTo().performClick()
            onNodeWithText("SB Luwang").performScrollTo().assertIsDisplayed()
            onNode(hasText("Omega Offset Printers") and hasAnyAncestor(isDialog())).performScrollTo().assertIsDisplayed()
            onNodeWithText("omegaoffsetprinters.in", substring = true).performScrollTo().performClick()
            val link = shadowOf(activity).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, link.action)
            assertEquals("https://omegaoffsetprinters.in", link.dataString)
            onNodeWithText("MiDaS v2.1 Small", substring = true).performScrollTo().performClick()
            onNodeWithText("Copyright (c) 2019 Intel ISL", substring = true).assertIsDisplayed()
            onNodeWithText("Back").performClick()
            onNodeWithText("Adaptive Retouch", substring = true).performScrollTo().performClick()
            onNodeWithText("AdaptivePhotoNet", substring = true).assertIsDisplayed()
            onNodeWithText("Back").performClick()
            onNodeWithText("Done").performClick()
            onNodeWithText("Allow camera").assertIsDisplayed()
        }
    }
}
