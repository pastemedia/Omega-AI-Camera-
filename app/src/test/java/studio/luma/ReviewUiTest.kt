package studio.luma

import android.net.Uri
import java.io.ByteArrayInputStream
import org.robolectric.Shadows.shadowOf
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
class ReviewUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun emptyThumbnailHasNoAction() {
        with(compose) {
            runOnUiThread { activity.setContent { LastPhoto(null,true) {} } }
            onNodeWithContentDescription("No photos yet").assertIsNotEnabled()
        }
    }

    @Test fun compareModesAndDngSharingAvailableEvenIfPreviewIsMissing() {
        val shot = Shot(Uri.parse("content://luma.test/camera"),Uri.parse("content://luma.test/processed"),
            "Saved",raw=Uri.parse("content://luma.test/raw"))
        var closed = false
        with(compose) {
            val resolver = shadowOf(activity.contentResolver)
            for (target in listOf(shot.original,shot.result)) {
                resolver.registerInputStream(target, ByteArrayInputStream(byteArrayOf()))
            }
            runOnUiThread { activity.setContent { MaterialTheme { Review(shot) {closed=true} } } }
            val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab)
            onNode(tab and hasText("Developed")).assertIsSelected()
            onNode(tab and hasText("Original")).performClick().assertIsSelected()
            onNodeWithText("Share DNG").assertIsDisplayed()
            onNodeWithContentDescription("Why this shot").assertDoesNotExist()
            onNodeWithContentDescription("Share photo").assertHasClickAction()
            onNodeWithContentDescription("Back to camera").performClick()
            runOnIdle { assertTrue(closed) }
        }
    }

    @Test fun shotDetailsScrollAndDismissWithoutChangingSelectedPhoto() {
        val notes = listOf(
            CaptureNote("Exposure", "You selected ISO 200 and 1/125 s."),
            CaptureNote("Focus", "You set the focus distance manually."),
            CaptureNote("White balance", "You chose daylight for this portrait."),
            CaptureNote("Flash", "Flash stayed off."),
            CaptureNote("Lens", "The rear camera captured the photo."),
            CaptureNote("Processing", "The original sensor data stayed intact."),
            CaptureNote("Development", "Luma developed a second JPEG from the DNG."),
            CaptureNote("Files", "Luma saved two JPEGs and one DNG.")
        )
        val shot = Shot(Uri.parse("content://luma.test/camera"), Uri.parse("content://luma.test/developed"),
            "Saved", raw = Uri.parse("content://luma.test/raw"), decisions = notes)
        with(compose) {
            val resolver = shadowOf(activity.contentResolver)
            for (target in listOf(shot.original, shot.result)) {
                resolver.registerInputStream(target, ByteArrayInputStream(byteArrayOf()))
            }
            runOnUiThread { activity.setContent { MaterialTheme { Review(shot) { error("Review closed") } } } }
            val originalTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and hasText("Original")
            onNode(originalTab).performClick()
            onNodeWithContentDescription("Why this shot").assertIsDisplayed().performClick()
            onNodeWithText("Why this shot").assertIsDisplayed()
            onNodeWithText(notes.first().title).assertIsDisplayed()
            onNodeWithText(notes.first().detail).assertIsDisplayed()
            onNodeWithText(notes.last().detail).performScrollTo().assertIsDisplayed()
            onNodeWithContentDescription("Close shot details").performClick()
            onNodeWithText(notes.last().detail).assertDoesNotExist()
            onNode(originalTab).assertIsSelected()
            onNodeWithText("Share DNG").assertIsDisplayed()
        }
    }
}
