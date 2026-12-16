package studio.luma

import android.graphics.Bitmap
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.robolectric.Shadows.shadowOf
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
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
            onNodeWithText("Edit").assertIsNotEnabled()
            onNodeWithText("Share DNG").assertIsDisplayed()
            onNodeWithContentDescription("Why this shot").assertDoesNotExist()
            onNodeWithContentDescription("Share photo").assertHasClickAction()
            onNodeWithContentDescription("Back to camera").performClick()
            runOnIdle { assertTrue(closed) }
        }
    }

    @Test fun editorPreviewIsBoundedAndReadableWithoutChangingTheOriginal() {
        val photo = Bitmap.createBitmap(900, 1800, Bitmap.Config.ARGB_8888)
        photo.eraseColor(0xffeabc19.toInt())
        val sample = editorSample(photo.asImageBitmap())
        assertEquals(220, sample.width)
        assertEquals(440, sample.height)
        assertEquals(Bitmap.Config.ARGB_8888, sample.config)
        assertEquals(0xffeabc19.toInt(), sample.getPixel(100, 200))
        assertEquals(1800, photo.height)
        assertEquals(0xffeabc19.toInt(), photo.getPixel(100, 200))
    }

    @Test fun rawOnlyOffersSharingWithoutEditing() {
        val uri = Uri.parse("content://luma.test/raw")
        val shot = Shot(uri, uri, "DNG saved", raw = uri)
        with(compose) {
            shadowOf(activity.contentResolver).registerInputStream(uri, ByteArrayInputStream(byteArrayOf()))
            runOnUiThread { activity.setContent { MaterialTheme { Review(shot) {} } } }
            onNodeWithText("Edit").assertDoesNotExist()
            onNodeWithText("RAW").assertIsDisplayed()
            onNodeWithContentDescription("Share photo").assertHasClickAction()
        }
    }

    @Test fun openingAndCancellingAnEditDoesNotPublishOrChangeTheOriginal() {
        with(compose) {
            val file = File.createTempFile("review-", ".jpg", activity.cacheDir)
            try {
                val image = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
                image.eraseColor(0xff568eec.toInt())
                file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                val bytes = file.readBytes()
                val uri = Uri.parse("content://luma.test/visible.jpg")
                shadowOf(activity.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
                val shot = Shot(uri, uri, "Saved")
                runOnUiThread {
                    activity.setContent {
                        MaterialTheme {
                            Review(shot, onEdited = { error("Cancelled edit was saved") }) { error("Review closed") }
                        }
                    }
                }
                waitUntil(10_000) { onAllNodes(hasText("Edit") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText("Edit").performClick()
                waitUntil(10_000) { onAllNodesWithText("Edit photo").fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText("Save copy").assertIsNotEnabled()
                onNodeWithText("Cancel").performClick()
                onNodeWithText("Original").assertIsDisplayed()
                onNodeWithText("Edit").assertIsEnabled()
                assertTrue(file.readBytes().contentEquals(bytes))
            } finally {
                file.delete()
            }
        }
    }

    @Test fun editedJpegKeepsItsOwnLabelAlongsideOriginalAndDng() {
        val shot = Shot(Uri.parse("content://luma.test/camera"), Uri.parse("content://luma.test/edit"),
            "Saved", raw = Uri.parse("content://luma.test/raw"), label = "Edited")
        with(compose) {
            for (uri in listOf(shot.original, shot.result)) {
                shadowOf(activity.contentResolver).registerInputStream(uri, ByteArrayInputStream(byteArrayOf()))
            }
            runOnUiThread { activity.setContent { MaterialTheme { Review(shot) {} } } }
            val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            onNode(tab and hasText("Edited")).assertIsSelected()
            onNode(tab and hasText("Original")).performClick().assertIsSelected()
            onNodeWithText("Share DNG").assertIsDisplayed()
        }
    }

    @Test @Config(qualifiers = "w568dp-h320dp-land-xhdpi")
    fun landscapeReviewKeepsComparisonNotesAndSharingOnOneRow() {
        val previews = System.getenv("LUMA_PREVIEW_DIR")?.let(::File)
        val bytes = previews?.resolve("finderview.jpg")?.takeIf { it.isFile }?.readBytes()
            ?: ByteArrayOutputStream().also { output ->
                val image = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
                image.eraseColor(0xff568eec.toInt())
                check(image.compress(Bitmap.CompressFormat.JPEG, 95, output))
            }.toByteArray()
        val shot = Shot(Uri.parse("content://luma.test/original.jpg"), Uri.parse("content://luma.test/edit.jpg"),
            "Saved", raw = Uri.parse("content://luma.test/raw"), label = "Edited",
            decisions = listOf(CaptureNote("Focus", "Focus was locked.")))
        with(compose) {
            for (target in listOf(shot.original, shot.result))
                shadowOf(activity.contentResolver).registerInputStream(target, ByteArrayInputStream(bytes))
            runOnUiThread { activity.setContent { MaterialTheme { Review(shot) {} } } }
            waitUntil(10_000) { onAllNodes(hasText("Edit") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription("Edited photo").assertIsDisplayed()
            val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            val original = onNode(tab and hasText("Original")).assertIsDisplayed()
            val originalBounds = original.fetchSemanticsNode().boundsInRoot
            val rawBounds = onNodeWithText("Share DNG").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(originalBounds.center.y, rawBounds.center.y, 2f)
            assertTrue(originalBounds.right < rawBounds.left)
            previews?.let { dir ->
                val bitmap = runOnIdle {
                    val root = activity.window.decorView
                    Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also {
                        root.draw(android.graphics.Canvas(it))
                    }
                }
                dir.resolve("review-landscape.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            original.performClick().assertIsSelected()
            onNodeWithContentDescription("Why this shot").assertIsDisplayed().performClick()
            onNodeWithText("Focus was locked.").assertIsDisplayed()
            onNodeWithContentDescription("Close shot details").performClick()
            original.assertIsSelected()
            onNodeWithContentDescription("Share photo").assertIsDisplayed()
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
